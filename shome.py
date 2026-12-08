"""Authenticated sHome cloud client for lighting and heating.

The MHPS request format is adapted from ripe-avocado/shome_ha under MIT.
See UPSTREAM-LICENSE and README.md for attribution.
"""

from __future__ import annotations

import asyncio
import hashlib
import math
import re
from dataclasses import asdict, dataclass
from datetime import UTC, datetime
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    import aiohttp

CLOUD = "https://shome-api.samsung-ihp.com/"
MHPS_TYPES = {
    "light": "jm",
    "dimming": "dm",
    "sensitive_light": "sjm",
    "boiler/bl": "bl",
    "boiler/br": "br",
}
LEGACY_MODELS = {"TD00000069": "light", "TD00000075": "heater"}


class SHomeError(Exception):
    def __init__(self, message: str, code: str = "cloud", status: int = 502, *, retry_after: int = 0):
        super().__init__(message)
        self.code = code
        self.status = status
        self.retry_after = retry_after


def login_wait_message(seconds: int) -> str:
    wait = f"{math.ceil(seconds / 60)}분" if seconds >= 60 else f"{seconds}초"
    return f"sHome 로그인이 제한됐어요. 약 {wait} 뒤에 다시 시도해 주세요."


@dataclass(frozen=True)
class Device:
    kind: str
    name: str
    room: str | None
    on: bool | None
    device_type: str
    address: str
    parent: str = ""
    current: float | None = None
    target: int | None = None
    minimum: int | None = None
    maximum: int | None = None

    @property
    def id(self) -> str:
        return f"{self.device_type}:{self.parent}:{self.address}"

    def public(self) -> dict:
        result = asdict(self)
        for key in ("device_type", "address", "parent"):
            result.pop(key)
        return {"id": self.id, **result}


def cloud_id(value) -> str | None:
    if value is None:
        return None
    value = str(value)
    return value if re.fullmatch(r"[A-Za-z0-9_-]{1,128}", value) else None


def number(value) -> float | None:
    try:
        value = float(value)
    except (TypeError, ValueError):
        return None
    return value if math.isfinite(value) else None


def target_degrees(value, minimum: int, maximum: int) -> int | None:
    value = number(value)
    return int(value) if value is not None and minimum <= value <= maximum else None


def power(value) -> bool | None:
    if value in ("1", 1, "ON", "on"):
        return True
    if value in ("0", 0, "OFF", "off"):
        return False
    return None


def records(data: dict, field: str) -> list[dict]:
    items = data.get(field)
    return [item for item in items if isinstance(item, dict)] if isinstance(items, list) else []


def label(value) -> str | None:
    return (value.strip() or None) if isinstance(value, str) else None


def signed(values: dict | None = None, *path_values: str) -> dict:
    query = {**(values or {}), "createDate": datetime.now(UTC).strftime("%Y%m%d%H%M%S")}
    payload = "IHRESTAPI" + "".join(path_values) + "".join(map(str, query.values()))
    return {**query, "hashData": hashlib.sha512(payload.encode()).hexdigest()}


class SHome:
    def __init__(self, http: aiohttp.ClientSession, *, endpoint: str = CLOUD, transport=None):
        self.http = http
        self.endpoint = endpoint
        self.transport = transport
        self.token: str | None = None
        self.wallpad: str | None = None
        self.protocol = "mhps"
        self.devices: dict[str, Device] = {}
        self.cookies: dict[str, str] = {}

    async def request(self, method: str, path: str, params: dict, *, version_check: bool = False) -> dict:
        headers = {
            "X-APP-VERSION": "3.1.48",
            "X-OS-TYPE": "ANDROID",
            "X-OS-VERSION": "13",
            "X-DEVICE-MODEL": "shome-mvp",
            "Accept-Language": "ko",
        }
        if self.token:
            headers["Authorization"] = f"Bearer {self.token}"
        elif version_check:
            headers["Authorization"] = "Bearer"

        if self.transport is not None:
            status, cookies, data = await self.transport(method, self.endpoint + path, params, headers,
                                                          self.cookies, 5 if version_check else 12)
            self.cookies.update(cookies)
            self.check_status(status)
        else:
            import aiohttp
            try:
                async with self.http.request(
                    method, self.endpoint + path, params=params, headers=headers,
                    cookies=self.cookies, allow_redirects=False,
                    timeout=aiohttp.ClientTimeout(total=5 if version_check else 12),
                ) as reply:
                    for name in ("JSESSIONID", "WMONID"):
                        if name in reply.cookies:
                            self.cookies[name] = reply.cookies[name].value
                    self.check_status(reply.status)
                    data = await reply.json(content_type=None)
            except (TimeoutError, aiohttp.ClientError, ValueError):
                raise SHomeError("sHome 서버와 통신할 수 없어요. 잠시 뒤 다시 시도해 주세요.") from None
        if not isinstance(data, dict):
            raise SHomeError("sHome 응답 형식을 읽을 수 없어요.")
        return data

    def check_status(self, status: int) -> None:
        if status == 401:
            if self.token:
                raise SHomeError("sHome 연결이 만료되었거나 조회 권한이 없어요.", "cloud_auth", 401)
            raise SHomeError("sHome에서 로그인을 거부했어요. 공식 앱의 계정을 확인해 주세요.", "login", 401)
        if status == 429:
            raise SHomeError("sHome 요청이 제한되었어요. 잠시 뒤 다시 시도해 주세요.", "rate_limit", 429)
        if not 200 <= status < 300:
            raise SHomeError(f"sHome 서버가 요청에 응답하지 못했어요. HTTP {status}")

    async def login(self, username: str, password: str, device_id: str) -> None:
        # The older device API uses the session cookies from the version check.
        try:
            await self.request(
                "GET", "v18/users/checkAppVersion",
                signed({"appName": "SHOME", "osType": "ANDROID", "currentVersion": "30148"}),
                version_check=True,
            )
        except SHomeError as error:
            if error.code == "rate_limit":
                raise

        encoded = hashlib.sha512(password.encode()).hexdigest()
        data = await self.request("PUT", "v18/users/login", signed({
            "userId": username,
            "password": encoded,
            "mobileDeviceIdno": device_id,
            "appRegstId": "",
            "language": "KOR",
        }))
        token = data.get("accessToken")
        if not isinstance(token, str) or not token:
            lock = number(data.get("loginLimitTimeCeil"))
            result = data.get("result")
            if (lock and lock > 0) or str(result) in {"1", "2"}:
                delay = math.ceil(lock) * 60 if lock and lock > 0 else 600
                raise SHomeError(login_wait_message(delay), "login", 401, retry_after=delay)
            suffix = f" (코드 {result})" if re.fullmatch(r"-?[0-9]{1,8}", str(result)) else ""
            raise SHomeError("sHome 로그인에 실패했어요. 공식 앱의 아이디와 비밀번호를 확인해 주세요." + suffix, "login", 401)

        self.token = token
        self.wallpad = cloud_id(data.get("ihdId"))
        self.protocol = "mhps" if str(data.get("isMhpsUser")) in {"1", "True"} else "legacy"

    async def mhps(self, path: str, *parameters: str) -> dict:
        return await self.request("GET", f"v18/mhps/auth/device/{path}", signed(None, *parameters))

    @staticmethod
    def mhps_device(device_type: str, item: dict, inventory: dict) -> Device | None:
        address = cloud_id(item.get("address"))
        if address is None:
            return None
        desc = inventory.get(MHPS_TYPES[device_type] + address, {})
        room = label(desc.get("location"))
        heating = device_type.startswith("boiler/")
        fallback = f"{'난방' if heating else '조명'} {address}"
        name = label(desc.get("name")) or room or fallback
        state = power(item.get("powerRoom" if device_type == "boiler/bl" else "power"))
        if not heating:
            if state is None and device_type in {"dimming", "sensitive_light"}:
                level = number(item.get("level"))
                state = level > 0 if level is not None else None
            return Device("light", name, room, state, device_type, address)

        minimum = 5 if device_type == "boiler/bl" else 10
        return Device(
            "heat", name, room, state, device_type, address,
            current=number(item.get("heatingRoom")),
            target=target_degrees(item.get("heatingDesireRoom"), minimum, 40),
            minimum=minimum, maximum=40,
        )

    async def mhps_devices(self) -> tuple[list[Device], int]:
        inventory_data = await self.mhps("all_list")
        inventory = {str(item.get("id")): item for item in records(inventory_data, "deviceList")}
        device_types = [
            device_type for device_type, prefix in MHPS_TYPES.items()
            if any(key.startswith(prefix) for key in inventory)
        ] or list(MHPS_TYPES)
        replies = await asyncio.gather(
            *(self.mhps(f"{device_type}/all_state") for device_type in device_types),
            return_exceptions=True,
        )
        devices = []
        failures = 0
        for device_type, reply in zip(device_types, replies, strict=True):
            if isinstance(reply, SHomeError):
                failures += 1
                continue
            if isinstance(reply, BaseException):
                raise reply
            for item in records(reply, "deviceList"):
                if device := self.mhps_device(device_type, item, inventory):
                    devices.append(device)
        if failures == len(replies):
            raise replies[0]
        return devices, failures

    async def legacy_state(self, device_type: str, parent: str) -> list[dict]:
        data = await self.request("GET", f"v18/settings/{device_type}/{parent}", signed(None, parent))
        return records(data, "deviceInfoList")

    @staticmethod
    def legacy_device(device_type: str, parent: str, item: dict) -> Device | None:
        address = cloud_id(item.get("deviceId"))
        if address is None:
            return None
        heating = device_type == "heater"
        name = label(item.get("nickname")) or f"{'난방' if heating else '조명'} {address}"
        state = number(item.get("deviceStatus"))
        state = state != 0 if state is not None else power(item.get("deviceStatus"))
        if not heating:
            return Device("light", name, None, state, device_type, address, parent=parent)
        current = number(item.get("currentTemp"))
        return Device(
            "heat", name, None, state, device_type, address, parent=parent,
            current=current if current is not None and 0 < current <= 60 else None,
            target=target_degrees(item.get("setTemp"), 5, 40),
            minimum=5, maximum=40,
        )

    async def legacy_devices(self) -> tuple[list[Device], int]:
        if not self.wallpad:
            raise SHomeError("로그인은 되었지만 sHome이 월패드 정보를 반환하지 않았어요.")
        path = f"v16/settings/{self.wallpad}/devices/"
        parents = {}
        offset = 0
        partial = 0
        while True:
            page = {"offset": str(offset), "limit": "3"} if offset else None
            try:
                data = await self.request("GET", path, signed(page, self.wallpad))
            except SHomeError:
                if not offset:
                    raise
                partial = 1
                break
            items = records(data, "deviceList")
            for item in items:
                device_type = LEGACY_MODELS.get(str(item.get("thngModelTypeId")))
                if device_type and (parent := cloud_id(item.get("thngId"))):
                    parents[parent] = device_type
            pagination = data.get("pagination")
            total = number(pagination.get("total")) if isinstance(pagination, dict) else None
            offset += len(items)
            if total is None or offset >= total:
                break
            if not items or offset >= 120:
                partial = 1
                break

        results = await asyncio.gather(
            *(self.legacy_state(device_type, parent) for parent, device_type in parents.items()),
            return_exceptions=True,
        )
        devices = []
        failures = 0
        for (parent, device_type), result in zip(parents.items(), results, strict=True):
            if isinstance(result, SHomeError):
                failures += 1
                continue
            if isinstance(result, BaseException):
                raise result
            for item in result:
                if device := self.legacy_device(device_type, parent, item):
                    devices.append(device)
        if results and failures == len(results):
            raise results[0]
        return devices, failures + partial

    async def discover(self) -> tuple[list[Device], int]:
        if self.protocol == "mhps":
            devices, failures = await self.mhps_devices()
        else:
            devices, failures = await self.legacy_devices()
        self.devices = {device.id: device for device in devices}
        return devices, failures

    async def mhps_heat_state(self, device: Device, field: str) -> dict:
        path = device.device_type
        try:
            current = await self.mhps(f"{path}/{device.address}/state", device.address)
        except SHomeError as error:
            if error.code != "cloud":
                raise
            current = {}

        if current.get(field) not in (None, ""):
            return current

        # Some panels report power fields only in the per-type status list.
        group = await self.mhps(f"{path}/all_state")
        for row in records(group, "deviceList"):
            if cloud_id(row.get("address")) == device.address:
                return {**current, **row}
        return current

    async def state(self, device: Device, action: str) -> Device:
        if self.protocol == "mhps":
            if device.kind == "heat":
                field = "heatingDesireRoom" if action == "temperature" else (
                    "powerRoom" if device.device_type == "boiler/bl" else "power"
                )
                item = await self.mhps_heat_state(device, field)
            else:
                item = await self.mhps(f"{device.device_type}/{device.address}/state", device.address)
            item = {**item, "address": device.address}
            info = {"name": device.name, "location": device.room}
            inventory = {MHPS_TYPES[device.device_type] + device.address: info}
            if updated := self.mhps_device(device.device_type, item, inventory):
                return updated
        else:
            for item in await self.legacy_state(device.device_type, device.parent):
                if str(item.get("deviceId")) == device.address:
                    if updated := self.legacy_device(device.device_type, device.parent, item):
                        return updated
        raise SHomeError("기기의 현재 상태를 다시 읽지 못했어요.")

    async def control(self, device: Device, action: str, value: bool | int) -> tuple[Device | None, bool]:
        if action == "temperature" and (
            device.kind != "heat" or device.minimum is None or device.maximum is None
            or not device.minimum <= value <= device.maximum
        ):
            raise SHomeError("이 난방 기기에 맞는 희망 온도를 선택해 주세요.", "temperature", 422)

        if self.protocol == "mhps":
            address = device.address
            path = f"{device.device_type}/{address}"
            if action == "temperature":
                degrees = str(value)
                await self.mhps(f"{path}/one_function/heatingdesireroom/{degrees}", address, "heatingdesireroom", degrees)
            elif device.device_type == "boiler/bl":
                state = await self.mhps_heat_state(device, "powerWater")
                water_state = power(state.get("powerWater"))
                if water_state is None:
                    # Heating-only panels can omit powerWater. Their command still takes
                    # a water argument; the upstream client uses 0 for those panels.
                    if state.get("powerWater") not in (None, "") or power(state.get("powerRoom")) is None:
                        raise SHomeError("난방 또는 온수 상태를 읽을 수 없어 난방 전원을 변경하지 않았어요.")
                water = "1" if water_state else "0"
                setting = "1" if value else "0"
                await self.mhps(f"{path}/power/{setting}/{water}", address, setting, water)
            else:
                setting = "1" if value else "0"
                await self.mhps(f"{path}/power/{setting}", address, setting)
        else:
            endpoint = "temperature" if action == "temperature" else "on-off"
            setting = str(value) if action == "temperature" else ("ON" if value else "OFF")
            path = f"v18/settings/{device.device_type}/{device.parent}/{device.address}/{endpoint}"
            await self.request("PUT", path, signed({"state": setting}, device.parent, device.address))

        updated = None
        heat_power = device.kind == "heat" and action == "power"
        for pause in ((1.2, 2.4, 3.6) if heat_power else (1.2, 2.4)):
            await asyncio.sleep(pause)
            try:
                updated = await self.state(device, action)
            except SHomeError as error:
                if error.code == "cloud_auth":
                    raise
                continue
            self.devices[device.id] = updated
            actual = updated.target if action == "temperature" else updated.on
            if actual == value:
                return updated, True
        return updated, False
