from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock, patch

from shome import Device, SHome, SHomeError


class LoginLimitTest(IsolatedAsyncioTestCase):
    async def test_uses_server_lock_duration(self):
        client = SHome(None)
        with patch.object(client, "request", side_effect=[{}, {"loginLimitTimeCeil": "10"}]):
            with self.assertRaises(SHomeError) as caught:
                await client.login("fixture", "fixture", "0011223344556677")
        self.assertEqual(caught.exception.retry_after, 600)
        self.assertIn("10분", str(caught.exception))

    async def test_known_lock_codes_default_to_ten_minutes(self):
        client = SHome(None)
        for result in (1, "2"):
            with self.subTest(result=result):
                with patch.object(client, "request", side_effect=[{}, {"result": result}]):
                    with self.assertRaises(SHomeError) as caught:
                        await client.login("fixture", "fixture", "0011223344556677")
                self.assertEqual(caught.exception.retry_after, 600)

    async def test_other_login_error_has_no_server_lock_duration(self):
        client = SHome(None)
        with patch.object(client, "request", side_effect=[{}, {"result": 3}]):
            with self.assertRaises(SHomeError) as caught:
                await client.login("fixture", "fixture", "0011223344556677")
        self.assertEqual(caught.exception.retry_after, 0)


class BoilerPowerTest(IsolatedAsyncioTestCase):
    async def check_power(self, *, water: int | None, turn_on: bool):
        client = SHome(AsyncMock())
        device = Device("heat", "거실", None, not turn_on, "boiler/bl", "01")
        room_power = int(device.on)
        commands = []

        async def request(path, *parameters):
            nonlocal room_power
            if path == "boiler/bl/01/state":
                return {"heatingRoom": 21}
            if path == "boiler/bl/all_state":
                current = {"address": "01", "powerRoom": room_power}
                if water is not None:
                    current["powerWater"] = water
                return {"deviceList": [
                    {"address": "02", "powerRoom": 0, "powerWater": 1}, current,
                ]}
            if path.startswith("boiler/bl/01/power/"):
                commands.append((path, parameters))
                room_power = int(turn_on)
                return {}
            self.fail(f"Unexpected cloud request: {path}")

        with patch.object(client, "mhps", side_effect=request), patch("shome.asyncio.sleep"):
            updated, confirmed = await client.control(device, "power", turn_on)

        setting = str(int(turn_on))
        water_setting = str(water or 0)
        self.assertEqual(commands, [(
            f"boiler/bl/01/power/{setting}/{water_setting}", ("01", setting, water_setting),
        )])
        self.assertTrue(confirmed)
        self.assertEqual(updated.on, turn_on)

    async def test_switch_on_when_panel_omits_water(self):
        await self.check_power(water=None, turn_on=True)

    async def test_switch_off_preserves_water_reported_in_status_list(self):
        await self.check_power(water=1, turn_on=False)
