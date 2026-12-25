"""A pretend Bluetooth LE gadget for the emulator test, made with Google's Bumble.

It joins the emulator's simulated radio, so the app can find it, connect, read, get live updates and
send values the way it would with a real device. Everything here is made up.

Usage: python3 fake_gadget.py [transport]     (default: android-netsim, the emulator's radio)
"""
import asyncio
import sys

from bumble.core import AdvertisingData
from bumble.device import Device
from bumble.gatt import Characteristic, CharacteristicValue, Descriptor, Service
from bumble.hci import Address
from bumble.transport import open_transport

P = Characteristic.Properties
READ, WRITE = Characteristic.READABLE, Characteristic.WRITEABLE
NAME = "Test gadget"
PRIVATE = "12345678-1234-5678-abcd-0123456789"


def services(received):
    level = Characteristic("2A19", P.READ | P.NOTIFY, READ, bytes([80]))
    store = {"v": b"\xd2\x00"}

    def write(_connection, value):
        store["v"] = bytes(value)
        received.append(bytes(value))
        print("GADGET received", bytes(value).hex(), flush=True)

    tank = Characteristic(
        PRIVATE + "ac", P.READ | P.WRITE, READ | WRITE,
        CharacteristicValue(read=lambda _c: store["v"], write=write),
        descriptors=[Descriptor("2901", READ, b"Water level"), Descriptor("2904", READ, bytes([6, 0xFF, 0xAD, 0x27, 1, 0, 0]))],
    )
    return level, [
        Service("180F", [level]),
        Service("180A", [
            Characteristic("2A29", P.READ, READ, b"Example Audio"),
            Characteristic("2A24", P.READ, READ, b"EA-100"),
        ]),
        Service(PRIVATE + "ab", [tank]),
    ]


def make(source, sink, received):
    device = Device.with_hci(NAME, Address("F0:5E:00:53:00:01"), source, sink)
    level, all_services = services(received)
    device.add_services(all_services)
    device.advertising_data = bytes(AdvertisingData([
        (AdvertisingData.FLAGS, bytes([0x06])),
        (AdvertisingData.COMPLETE_LOCAL_NAME, NAME.encode()),
        (AdvertisingData.INCOMPLETE_LIST_OF_16_BIT_SERVICE_CLASS_UUIDS, bytes([0x0F, 0x18])),
    ]))
    return device, level


async def run(device, level):
    await device.power_on()
    await device.start_advertising(auto_restart=True)
    print("GADGET ready", flush=True)
    percent = 80
    while True:
        await asyncio.sleep(1)
        percent = 20 if percent <= 20 else percent - 1
        level.value = bytes([percent])
        await device.notify_subscribers(level)


async def main():
    spec = sys.argv[1] if len(sys.argv) > 1 else "android-netsim"
    async with await open_transport(spec) as (source, sink):
        device, level = make(source, sink, [])
        await run(device, level)


if __name__ == "__main__":
    asyncio.run(main())
