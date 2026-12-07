from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock, patch

from shome import Device, SHome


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
