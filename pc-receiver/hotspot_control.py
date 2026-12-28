import asyncio
from dataclasses import dataclass


@dataclass(frozen=True)
class HotspotConfiguration:
    ssid: str
    passphrase: str
    already_running: bool = False


def _create_manager():
    try:
        from winsdk.windows.networking.connectivity import NetworkInformation
        from winsdk.windows.networking.networkoperators import NetworkOperatorTetheringManager
    except ImportError as error:
        raise RuntimeError(
            "Windows hotspot controls are unavailable. Install the MSIX app with its Wi-Fi control capability."
        ) from error

    profile = NetworkInformation.get_internet_connection_profile()
    if profile is None:
        raise RuntimeError(
            "Windows has no active connection profile. Select a sharing source in Mobile Hotspot settings first."
        )
    return NetworkOperatorTetheringManager.create_from_connection_profile(profile)


async def start_saved_hotspot() -> HotspotConfiguration:
    from winsdk.windows.networking.networkoperators import (
        TetheringOperationStatus,
        TetheringOperationalState,
    )

    manager = _create_manager()
    config = manager.get_current_access_point_configuration()
    if manager.tethering_operational_state == TetheringOperationalState.ON:
        return HotspotConfiguration(config.ssid, config.passphrase, already_running=True)

    result = await manager.start_tethering_async()
    if result.status != TetheringOperationStatus.SUCCESS:
        detail = result.additional_error_message
        message = f"Windows could not start Mobile Hotspot ({result.status})."
        if detail:
            message = f"{message} {detail}"
        raise RuntimeError(message)
    return HotspotConfiguration(config.ssid, config.passphrase)


async def stop_saved_hotspot() -> bool:
    from winsdk.windows.networking.networkoperators import (
        TetheringOperationStatus,
        TetheringOperationalState,
    )

    manager = _create_manager()
    if manager.tethering_operational_state != TetheringOperationalState.ON:
        return False

    result = await manager.stop_tethering_async()
    if result.status != TetheringOperationStatus.SUCCESS:
        detail = result.additional_error_message
        message = f"Windows could not stop Mobile Hotspot ({result.status})."
        if detail:
            message = f"{message} {detail}"
        raise RuntimeError(message)
    return True


def start_saved_hotspot_sync() -> HotspotConfiguration:
    return asyncio.run(start_saved_hotspot())


def stop_saved_hotspot_sync() -> bool:
    return asyncio.run(stop_saved_hotspot())
