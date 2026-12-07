import asyncio
import hashlib
import re
import secrets
import time
from contextlib import asynccontextmanager, suppress
from dataclasses import dataclass, field
from pathlib import Path
from typing import Literal

import aiohttp
from fastapi import FastAPI, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field, SecretStr, StrictBool, StrictInt, model_validator

from shome import SHome, SHomeError

ROOT = Path(__file__).parent
SESSION_COOKIE = "shome_session"
INSTALL_COOKIE = "shome_install"
SESSION_SECONDS = 30 * 60


@dataclass
class Session:
    client: SHome
    last_seen: float
    lock: asyncio.Lock = field(default_factory=asyncio.Lock)


class LoginBody(BaseModel):
    username: str = Field(min_length=1, max_length=150)
    password: SecretStr = Field(min_length=1, max_length=200)


class Command(BaseModel):
    id: str = Field(min_length=1, max_length=350)
    action: Literal["power", "temperature"]
    value: StrictBool | StrictInt

    @model_validator(mode="after")
    def validate_value(self):
        if (self.action == "power" and type(self.value) is not bool) or (
            self.action == "temperature" and type(self.value) is not int
        ):
            raise ValueError("Invalid value for action.")
        return self


def create_app(client_factory=SHome) -> FastAPI:
    sessions: dict[str, Session] = {}
    login_delays: dict[str, float] = {}
    pending_logins: set[str] = set()

    async def remove_session(token: str) -> None:
        session = sessions.pop(token, None)
        if session:
            async with session.lock:
                await session.client.http.close()

    async def reap() -> None:
        while True:
            await asyncio.sleep(60)
            now = time.monotonic()
            for token, session in list(sessions.items()):
                if now - session.last_seen >= SESSION_SECONDS and not session.lock.locked():
                    await remove_session(token)
            for key, until in list(login_delays.items()):
                if until <= now:
                    login_delays.pop(key)

    @asynccontextmanager
    async def lifespan(_app):
        worker = asyncio.create_task(reap())
        try:
            yield
        finally:
            worker.cancel()
            with suppress(asyncio.CancelledError):
                await worker
            await asyncio.gather(*(remove_session(token) for token in list(sessions)))

    app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
    app.mount("/static", StaticFiles(directory=ROOT / "static"), name="static")

    @app.middleware("http")
    async def protect(request: Request, call_next):
        if request.method in {"POST", "PUT"} and (
            request.headers.get("content-type", "").split(";", 1)[0] != "application/json"
            or request.headers.get("sec-fetch-site") in {"cross-site", "same-site"}
        ):
            return JSONResponse({"message": "이 화면에서 다시 시도해 주세요."}, status_code=403)
        response = await call_next(request)
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["Content-Security-Policy"] = (
            "default-src 'self'; script-src 'self'; style-src 'self'; "
            "img-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'"
        )
        if not request.url.path.startswith("/static/"):
            response.headers["Cache-Control"] = "no-store"
        return response

    @app.exception_handler(SHomeError)
    async def shome_failure(_request: Request, error: SHomeError):
        return JSONResponse({"message": str(error), "code": error.code}, status_code=error.status)

    @app.exception_handler(RequestValidationError)
    async def bad_input(_request: Request, _error: RequestValidationError):
        return JSONResponse({"message": "입력값을 확인해 주세요."}, status_code=422)

    def active_session(request: Request) -> Session:
        session = sessions.get(request.cookies.get(SESSION_COOKIE, ""))
        if not session or time.monotonic() - session.last_seen >= SESSION_SECONDS:
            raise SHomeError("sHome에 다시 로그인해 주세요.", "session", 401)
        session.last_seen = time.monotonic()
        return session

    @app.get("/")
    async def home():
        return FileResponse(ROOT / "static" / "index.html")

    @app.get("/api/session")
    async def check_session(request: Request):
        session = active_session(request)
        return {"protocol": session.client.protocol}

    @app.post("/api/login")
    async def login(body: LoginBody, request: Request, response: Response):
        username = body.username.strip()
        if not username:
            raise SHomeError("sHome 아이디를 입력해 주세요.", "login", 422)
        login_key = hashlib.sha256(username.encode()).hexdigest()
        if login_key in pending_logins or login_delays.get(login_key, 0) > time.monotonic():
            raise SHomeError("잠시 뒤 다시 로그인해 주세요.", "rate_limit", 429)
        pending_logins.add(login_key)
        current_install = request.cookies.get(INSTALL_COOKIE, "")
        install = current_install if re.fullmatch(r"[0-9a-f]{16}", current_install) else secrets.token_hex(8)
        http = aiohttp.ClientSession(trust_env=True, cookie_jar=aiohttp.DummyCookieJar())
        try:
            client = client_factory(http)
            await client.login(username, body.password.get_secret_value(), install)
        except BaseException as error:
            await http.close()
            if isinstance(error, SHomeError) and error.code == "login":
                login_delays[login_key] = time.monotonic() + 20
            raise
        finally:
            pending_logins.discard(login_key)

        await remove_session(request.cookies.get(SESSION_COOKIE, ""))
        token = secrets.token_urlsafe(32)
        sessions[token] = Session(client, time.monotonic())
        secure = request.url.scheme == "https" or request.headers.get("x-forwarded-proto") == "https"
        cookie_options = {"secure": secure, "httponly": True, "samesite": "strict"}
        response.set_cookie(SESSION_COOKIE, token, **cookie_options)
        response.set_cookie(INSTALL_COOKIE, install, max_age=31536000, **cookie_options)
        return {"protocol": client.protocol}

    @app.post("/api/logout")
    async def logout(request: Request, response: Response):
        await remove_session(request.cookies.get(SESSION_COOKIE, ""))
        response.delete_cookie(SESSION_COOKIE)
        return {"ok": True}

    @app.get("/api/devices")
    async def devices(request: Request):
        session = active_session(request)
        async with session.lock:
            result, failures = await session.client.discover()
        return {"devices": [device.public() for device in result], "partial": failures > 0}

    @app.put("/api/device")
    async def control(body: Command, request: Request):
        session = active_session(request)
        async with session.lock:
            device = session.client.devices.get(body.id)
            if device is None:
                raise SHomeError("기기 목록을 새로고침한 뒤 다시 시도해 주세요.", "device", 404)
            state, confirmed = await session.client.control(device, body.action, body.value)
        return {"device": state.public() if state else None, "confirmed": confirmed}

    return app


app = create_app()
