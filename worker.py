"""Cloudflare entry point for the existing RamianShome web interface."""
import asyncio
import hashlib
import json
import re
import secrets
import time
from dataclasses import asdict
from http.cookies import SimpleCookie
from urllib.parse import urlencode, urlsplit

from js import AbortSignal, Headers, Object, Request as JSRequest, fetch as js_fetch
from pyodide.ffi import to_js
from workers import DurableObject, WorkerEntrypoint, Response

from shome import Device, SHome, SHomeError

SESSION_LIFETIME = 90 * 24 * 60 * 60
COOKIE = "shome_session"
INSTALL = "shome_install"


def response(data, status=200, cookies=()):
    headers = Headers.new()
    headers.set("Content-Type", "application/json; charset=utf-8")
    headers.set("Cache-Control", "no-store")
    headers.set("X-Content-Type-Options", "nosniff")
    for cookie in cookies:
        headers.append("Set-Cookie", cookie)
    return Response(json.dumps(data, ensure_ascii=False), status=status, headers=headers)


def cookie(request, name):
    jar = SimpleCookie()
    jar.load(request.headers.get("Cookie") or "")
    return jar[name].value if name in jar else ""


def set_cookie(name, value, max_age=None):
    age = "" if max_age is None else f"; Max-Age={max_age}"
    return f"{name}={value}; Path=/; HttpOnly; Secure; SameSite=Strict{age}"


async def upstream(method, url, params, headers, cookies, timeout):
    headers = dict(headers)
    if cookies:
        headers["Cookie"] = "; ".join(f"{key}={value}" for key, value in cookies.items())
    try:
        reply = await js_fetch(url + "?" + urlencode(params), to_js({
            "method": method, "headers": headers, "redirect": "manual",
            "signal": AbortSignal.timeout(timeout * 1000),
        }, dict_converter=Object.fromEntries))
        returned = {}
        for value in reply.headers.getSetCookie():
            jar = SimpleCookie()
            jar.load(value)
            for name in ("JSESSIONID", "WMONID"):
                if name in jar:
                    returned[name] = jar[name].value
        data = json.loads(await reply.text()) if 200 <= reply.status < 300 else {}
        return reply.status, returned, data
    except Exception:
        raise SHomeError("sHome 서버와 통신할 수 없어요. 잠시 뒤 다시 시도해 주세요.") from None


async def body(request):
    try:
        raw = await request.text()
        value = json.loads(raw) if len(raw) <= 4096 else None
    except (UnicodeError, ValueError):
        value = None
    if not isinstance(value, dict):
        raise SHomeError("입력값을 확인해 주세요.", "input", 422)
    return value


class Default(WorkerEntrypoint):
    async def fetch(self, request):
        url = urlsplit(request.url)
        route = url.path
        if not route.startswith("/api/"):
            if route not in {"/", "/static/app.js", "/static/styles.css", "/static/living-room.jpg"}:
                return Response("Not found", status=404)
            path = "/" if route == "/" else route.removeprefix("/static")
            asset = await self.env.ASSETS.fetch(JSRequest.new(f"{url.scheme}://{url.netloc}{path}", request.js_object))
            return asset
        if request.method in {"POST", "PUT"}:
            origin = request.headers.get("Origin")
            if (request.headers.get("Content-Type") or "").split(";")[0] != "application/json" or (
                origin and origin != f"{url.scheme}://{url.netloc}"
            ) or request.headers.get("Sec-Fetch-Site") in {"cross-site", "same-site"}:
                return response({"message": "이 화면에서 다시 시도해 주세요."}, 403)
        if route == "/api/login" and request.method == "POST":
            try:
                values = await body(request.clone())
            except SHomeError as error:
                return response({"message": str(error)}, error.status)
            username, password = values.get("username"), values.get("password")
            if not isinstance(username, str) or not 1 <= len(username.strip()) <= 150 or not isinstance(password, str) or not 1 <= len(password) <= 200:
                return response({"message": "아이디와 비밀번호를 확인해 주세요."}, 422)
            key = hashlib.sha256(username.strip().encode()).hexdigest()
            account = self.env.SESSION.getByName("login:" + key)
            return await account.fetch(request.js_object)
        token = cookie(request, COOKIE)
        if not re.fullmatch(r"[0-9a-f]{64}", token):
            return response({"message": "sHome에 다시 로그인해 주세요.", "code": "session"}, 401)
        return await self.env.SESSION.getByName("session:" + token).fetch(request.js_object)


class Session(DurableObject):
    def __init__(self, ctx, env):
        super().__init__(ctx, env)
        self.storage = ctx.storage
        self.env = env
        self.lock = asyncio.Lock()

    async def fetch(self, request):
        async with self.lock:
            try:
                return await self.handle(request)
            except SHomeError as error:
                if error.code == "cloud_auth":
                    await self.storage.delete("session")
                    await self.storage.deleteAlarm()
                    return response({"message": "직방 로그인이 만료됐어요. 다시 로그인해 주세요.", "code": "session"},
                                    401, cookies=[set_cookie(COOKIE, "", 0)])
                return response({"message": str(error), "code": error.code}, error.status)

    async def handle(self, request):
        route = urlsplit(request.url).path
        method = request.method
        if (method, route) == ("POST", "/internal/session"):
            raw = await request.text()
            await self.storage.put("session", raw)
            await self.storage.setAlarm(int((time.time() + SESSION_LIFETIME) * 1000))
            return response({"ok": True})
        client = SHome(None, transport=upstream)
        if (method, route) == ("POST", "/api/login"):
            return await self.login(request, client)
        raw = await self.storage.get("session")
        if raw is None:
            return response({"message": "sHome에 다시 로그인해 주세요.", "code": "session"}, 401)
        stored = json.loads(raw)
        if stored["expires"] <= time.time():
            await self.storage.deleteAll()
            await self.storage.deleteAlarm()
            return response({"message": "sHome에 다시 로그인해 주세요.", "code": "session"}, 401,
                            cookies=[set_cookie(COOKIE, "", 0)])
        if (method, route) == ("POST", "/api/logout"):
            await self.storage.deleteAll()
            await self.storage.deleteAlarm()
            return response({"ok": True}, cookies=[set_cookie(COOKIE, "", 0)])
        client.token = stored["token"]
        client.protocol = stored["protocol"]
        client.wallpad = stored["wallpad"]
        client.cookies = stored["cookies"]
        client.devices = {key: Device(**value) for key, value in stored["devices"].items()}
        if (method, route) == ("GET", "/api/session"):
            result = {"protocol": client.protocol}
        elif (method, route) == ("GET", "/api/devices"):
            devices, failures = await client.discover()
            result = {"devices": [item.public() for item in devices], "partial": failures > 0}
        elif (method, route) == ("PUT", "/api/device"):
            value = await body(request)
            action, setting, device_id = value.get("action"), value.get("value"), value.get("id")
            if not isinstance(device_id, str) or not (
                (action == "power" and type(setting) is bool) or (action == "temperature" and type(setting) is int)
            ):
                return response({"message": "입력값을 확인해 주세요."}, 422)
            device = client.devices.get(device_id)
            if device is None:
                return response({"message": "기기 목록을 새로고침해 주세요.", "code": "device"}, 404)
            state, confirmed = await client.control(device, action, setting)
            result = {"device": state.public() if state else None, "confirmed": confirmed}
        else:
            return response({"message": "요청을 찾지 못했어요."}, 404)
        session = self.pack(client)
        await self.storage.put("session", json.dumps(session))
        await self.storage.setAlarm(int(session["expires"] * 1000))
        return response(result, cookies=[set_cookie(COOKIE, cookie(request, COOKIE), SESSION_LIFETIME)])

    @staticmethod
    def pack(client):
        return {"token": client.token, "protocol": client.protocol, "wallpad": client.wallpad,
                "cookies": client.cookies, "expires": time.time() + SESSION_LIFETIME,
                "devices": {key: asdict(device) for key, device in client.devices.items()}}

    async def login(self, request, client):
        if float(await self.storage.get("retryAt") or 0) > time.time():
            return response({"message": "잠시 뒤 다시 로그인해 주세요.", "code": "rate_limit"}, 429)
        values = await body(request)
        install = cookie(request, INSTALL)
        if not re.fullmatch(r"[0-9a-f]{16}", install):
            install = secrets.token_hex(8)
        try:
            await client.login(values["username"].strip(), values["password"], install)
        except SHomeError:
            until = time.time() + 20
            await self.storage.put("retryAt", until)
            await self.storage.setAlarm(int(until * 1000))
            raise
        token = secrets.token_hex(32)
        stub = self.env.SESSION.getByName("session:" + token)
        created = await stub.fetch("https://session.internal/internal/session", method="POST",
                                   body=json.dumps(self.pack(client)))
        if created.status != 200:
            raise SHomeError("로그인 정보를 저장하지 못했어요.")
        previous = cookie(request, COOKIE)
        if re.fullmatch(r"[0-9a-f]{64}", previous):
            await self.env.SESSION.getByName("session:" + previous).fetch(
                "https://session.internal/api/logout", method="POST")
        return response({"protocol": client.protocol}, cookies=[
            set_cookie(COOKIE, token, SESSION_LIFETIME), set_cookie(INSTALL, install, 31536000)])

    async def alarm(self):
        async with self.lock:
            stored = await self.storage.get("session")
            expires = json.loads(stored)["expires"] if stored else float(await self.storage.get("retryAt") or 0)
            if expires > time.time():
                await self.storage.setAlarm(int(expires * 1000) + 1)
            else:
                await self.storage.deleteAll()
