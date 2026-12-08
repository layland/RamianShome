"""Cloudflare entry point for the existing RamianShome web interface."""
import asyncio
import hashlib
import hmac
import math
import json
import re
import secrets
import time
from dataclasses import asdict
from http.cookies import SimpleCookie
from urllib.parse import parse_qs, urlencode, urlsplit

from js import AbortSignal, Headers, Object, Request as JSRequest, fetch as js_fetch
from pyodide.ffi import to_js
from workers import DurableObject, WorkerEntrypoint, Response

from shome import Device, SHome, SHomeError, login_wait_message

SESSION_LIFETIME = 90 * 24 * 60 * 60
COOKIE = "shome_session"
INSTALL = "shome_install"
FAMILY_COOKIE = "__Host-ramian_family"
FAMILY_LIFETIME = 90 * 24 * 60 * 60
FAMILY_WINDOW = 15 * 60
FAMILY_ATTEMPTS = 8
INVITE_LIFETIME = 24 * 60 * 60


def response(data, status=200, cookies=(), retry_after=0):
    headers = Headers.new()
    headers.set("Content-Type", "application/json; charset=utf-8")
    headers.set("Cache-Control", "no-store")
    headers.set("X-Content-Type-Options", "nosniff")
    if retry_after > 0:
        headers.set("Retry-After", str(retry_after))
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


def family_signature(code, payload):
    return hmac.new(code.encode(), ("ramianshome-family-v1:" + payload).encode(), hashlib.sha256).hexdigest()


def family_role(request, code):
    value = cookie(request, FAMILY_COOKIE)
    match = re.fullmatch(r"((?:(admin|guest)\.)?([0-9]{1,12})\.[0-9a-f]{32})\.([0-9a-f]{64})", value)
    if not match:
        return None
    payload, role, expires, signature = match.groups()
    if int(expires) > time.time() and hmac.compare_digest(signature, family_signature(code, payload)):
        return role or "guest"
    return None


def invite_stub(env, secret, invite):
    return env.SESSION.getByName("invite:" + family_signature(secret, invite))


async def create_invite(env, secret):
    invite = "invite-" + secrets.token_urlsafe(18)
    issued = await invite_stub(env, secret, invite).fetch(
        "https://session.internal/internal/invite/create", method="POST")
    if issued.status != 200:
        return response({"message": "초대 코드를 만들지 못했어요. 다시 시도해 주세요."}, 503)
    return response({"invite": invite})


def family_page(message="", status=200):
    return Response(f"""<!doctype html>
<html lang="ko"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>우리집 · 가족 접속</title>
<style>
body{{margin:0;padding:24px;min-height:85vh;display:grid;place-items:center;background:#faf7f2;color:#292633;font:16px system-ui,sans-serif}}
main{{width:min(100%,360px);box-sizing:border-box;background:white;border-radius:24px;padding:28px}}
h1{{margin:0 0 20px;font-size:30px}} label{{display:block;font-weight:600}} p{{color:#8e3c31}}
input,button{{display:block;box-sizing:border-box;width:100%;min-height:48px;border-radius:12px;font:inherit;margin-top:10px}}
input{{border:1px solid #796981;padding:0 12px}} button{{border:0;background:#5d4389;color:white;font-weight:700}}
</style><main><h1>우리집</h1>
<form method="post" action="/family">
<label for="code">가족 접속 코드</label>
<input id="code" name="code" type="password" maxlength="128" autocomplete="current-password" required>
<p role="status">{message}</p><button type="submit">열기</button>
</form></main></html>""", status=status, headers={
        "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store",
        "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'",
        "Referrer-Policy": "same-origin", "X-Content-Type-Options": "nosniff",
    })


async def unlock_family(request, env, code, origin):
    content_type = (request.headers.get("Content-Type") or "").split(";", 1)[0]
    if (request.headers.get("Origin") != origin or content_type != "application/x-www-form-urlencoded"
            or request.headers.get("Sec-Fetch-Site") in {"cross-site", "same-site"}):
        return family_page("이 화면에서 다시 시도해 주세요.", 403)
    raw = await request.text()
    if len(raw) > 1024:
        return family_page("접속 코드를 확인해 주세요.", 400)
    entered = parse_qs(raw).get("code", [""])[0]
    if not 1 <= len(entered) <= 128:
        return family_page("접속 코드를 확인해 주세요.", 400)
    ip = request.headers.get("CF-Connecting-IP") or "unknown"
    key = hashlib.sha256(ip.encode()).hexdigest()
    limit = await env.SESSION.getByName("family:" + key).fetch(
        "https://session.internal/internal/family-attempt", method="POST")
    if limit.status != 200:
        return family_page("시도 횟수가 많아요. 15분 뒤 다시 시도해 주세요.", 429)
    role = "admin"
    if not hmac.compare_digest(entered.encode(), code.encode()):
        if not re.fullmatch(r"invite-[A-Za-z0-9_-]{24}", entered):
            return family_page("접속 코드가 맞지 않아요.", 401)
        claimed = await invite_stub(env, code, entered).fetch(
            "https://session.internal/internal/invite/redeem", method="POST")
        if claimed.status != 200:
            return family_page("초대 코드가 만료됐거나 이미 사용됐어요.", 401)
        role = "guest"
    payload = f"{role}.{int(time.time()) + FAMILY_LIFETIME}.{secrets.token_hex(16)}"
    return Response("", status=303, headers={
        "Location": "/", "Cache-Control": "no-store",
        "Set-Cookie": set_cookie(FAMILY_COOKIE, payload + "." + family_signature(code, payload), FAMILY_LIFETIME),
    })


class Default(WorkerEntrypoint):
    async def fetch(self, request):
        url = urlsplit(request.url)
        route = url.path
        code = getattr(self.env, "FAMILY_ACCESS_CODE", None)
        if not isinstance(code, str) or not 16 <= len(code) <= 128:
            return Response("가족 접속 코드를 설정하는 중이에요.", status=503,
                            headers={"Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store"})
        if (request.method, route) == ("POST", "/family"):
            return await unlock_family(request, self.env, code, f"{url.scheme}://{url.netloc}")
        if (request.method, route) == ("GET", "/family"):
            return family_page()
        role = family_role(request, code)
        if role is None:
            if route == "/" and request.method == "GET":
                return family_page()
            return response({"message": "홈 화면에서 가족 접속 코드를 입력해 주세요.", "code": "family"}, 401)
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
        if (request.method, route) == ("GET", "/api/family"):
            return response({"canInvite": role == "admin"})
        if (request.method, route) == ("POST", "/api/family/invites"):
            if role != "admin" or request.headers.get("Origin") != f"{url.scheme}://{url.netloc}":
                return response({"message": "관리자만 초대 코드를 만들 수 있어요."}, 403)
            return await create_invite(self.env, code)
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
        if (method, route) == ("POST", "/internal/invite/create"):
            if await self.storage.get("inviteExpiry") is not None:
                return response({"ok": False}, 409)
            expires = int(time.time()) + INVITE_LIFETIME
            await self.storage.put("inviteExpiry", expires)
            await self.storage.setAlarm(expires * 1000)
            return response({"ok": True})
        if (method, route) == ("POST", "/internal/invite/redeem"):
            expires = await self.storage.get("inviteExpiry")
            if not expires or expires <= time.time():
                return response({"ok": False}, 404)
            await self.storage.delete("inviteExpiry")
            await self.storage.deleteAlarm()
            return response({"ok": True})
        if (method, route) == ("POST", "/internal/family-attempt"):
            now = int(time.time())
            bucket = json.loads(await self.storage.get("familyAttempts") or "[0,0]")
            expires, attempts = bucket
            if expires <= now:
                expires, attempts = now + FAMILY_WINDOW, 0
            if attempts >= FAMILY_ATTEMPTS:
                return response({"ok": False}, 429)
            await self.storage.put("familyAttempts", json.dumps([expires, attempts + 1]))
            await self.storage.setAlarm(expires * 1000)
            return response({"ok": True})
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
        remaining = math.ceil(float(await self.storage.get("retryAt") or 0) - time.time())
        if remaining > 0:
            return response({"message": login_wait_message(remaining), "code": "rate_limit"},
                            429, retry_after=remaining)
        values = await body(request)
        install = cookie(request, INSTALL)
        if not re.fullmatch(r"[0-9a-f]{16}", install):
            install = secrets.token_hex(8)
        try:
            await client.login(values["username"].strip(), values["password"], install)
        except SHomeError as error:
            until = time.time() + (error.retry_after or 20)
            await self.storage.put("retryAt", until)
            await self.storage.setAlarm(math.ceil(until * 1000))
            return response({"message": str(error), "code": error.code}, error.status,
                            cookies=[set_cookie(INSTALL, install, 31536000)], retry_after=error.retry_after)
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
            if stored:
                expires = json.loads(stored)["expires"]
            else:
                family = json.loads(await self.storage.get("familyAttempts") or "[0,0]")
                expires = max(family[0], float(await self.storage.get("retryAt") or 0),
                              int(await self.storage.get("inviteExpiry") or 0))
            if expires > time.time():
                await self.storage.setAlarm(int(expires * 1000) + 1)
            else:
                await self.storage.deleteAll()
