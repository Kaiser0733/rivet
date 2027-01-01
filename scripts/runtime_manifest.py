"""Validate the app-owned process service and its narrow Android capability set."""

import re
from xml.etree import ElementTree

ANDROID = "{http://schemas.android.com/apk/res/android}"
EXPECTED_SERVICE = "com.kaiser.rivet.runtime.PersistentProcessService"
MODEL_DOWNLOAD_SERVICE = "com.kaiser.rivet.local.ModelDownloadService"
EXISTING_STARTUP_PROVIDER = "androidx.startup.InitializationProvider"
EXISTING_PROFILE_RECEIVER = "androidx.profileinstaller.ProfileInstallReceiver"
FILE_PROVIDER = "androidx.core.content.FileProvider"
SHARED_FILES_SUFFIX = ".shared-files"
BROWSER_UPLOADS_SUFFIX = ".browser-uploads"
PHONE_CAPTURE_SERVICE = "com.kaiser.rivet.ui.phone.PhoneCaptureService"
TERMUX_PACKAGE = "com.termux"
FIREFOX_RELAY_SERVICE = "com.kaiser.rivet.browser.FirefoxRelayService"
SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
SHIZUKU_PROVIDER = "rikka.shizuku.ShizukuProvider"
SHIZUKU_AUTHORITY_SUFFIX = ".shizuku"
SHIZUKU_API_PERMISSION = "moe.shizuku.manager.permission.API_V23"
SHIZUKU_PROVIDER_PERMISSION = "android.permission.INTERACT_ACROSS_USERS_FULL"
TERMUX_RECEIVER = "com.kaiser.rivet.runtime.TermuxResultReceiver"
ALARM_JOB = "com.kaiser.rivet.alarm.ModelAlarmJob"
ALARM_WAKE_SERVICE = "com.kaiser.rivet.alarm.AlarmWakeService"
ALARM_RECEIVER = "com.kaiser.rivet.alarm.ModelAlarmReceiver"
ALARM_ACTIONS = {
    "android.intent.action.BOOT_COMPLETED",
    "android.intent.action.MY_PACKAGE_REPLACED",
    "android.intent.action.TIME_SET",
    "android.intent.action.TIMEZONE_CHANGED",
    "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
}
ALLOWED_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
    "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.SCHEDULE_EXACT_ALARM",
    "android.permission.WAKE_LOCK",
    "com.kaiser.rivet.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
    "com.termux.permission.RUN_COMMAND",
    SHIZUKU_API_PERMISSION,
}
REQUIRED_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.SCHEDULE_EXACT_ALARM",
    "android.permission.WAKE_LOCK",
}
FORBIDDEN_PERMISSIONS = {
    "android.permission.MANAGE_EXTERNAL_STORAGE",
    "android.permission.READ_EXTERNAL_STORAGE",
    "android.permission.WRITE_EXTERNAL_STORAGE",
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "android.permission.QUERY_ALL_PACKAGES",
    "android.permission.BIND_ACCESSIBILITY_SERVICE",
    "android.permission.SYSTEM_ALERT_WINDOW",
}


def _elements(xmltree: str, tag: str) -> list[str]:
    lines = xmltree.splitlines()
    sections = []
    for index, line in enumerate(lines):
        match = re.match(r"^( *)E: ([\w-]+)(?:\s|\(|$)", line)
        if not match or match.group(2) != tag:
            continue
        indent = len(match.group(1))
        end = len(lines)
        for next_index in range(index + 1, len(lines)):
            next_element = re.match(r"^( *)E: [\w-]+(?:\s|\(|$)", lines[next_index])
            if next_element and len(next_element.group(1)) <= indent:
                end = next_index
                break
        sections.append("\n".join(lines[index:end]))
    return sections


def _attribute(section: str, name: str) -> str | None:
    values = [line.split("=", 1)[1].strip() for line in section.splitlines()
              if line.lstrip().startswith("A:") and name in line]
    if not values:
        return None
    assert len(values) == 1, f"expected one {name} attribute"
    return values[0]


def _own_attribute(section: str, name: str) -> str | None:
    """Read an attribute from the section root, not a nested child element."""
    lines = section.splitlines()
    root = re.match(r"^( *)E: [\w-]+", lines[0]) if lines else None
    if not root:
        return None
    values = []
    for line in lines[1:]:
        stripped = line.lstrip()
        if stripped.startswith("E:"):
            break
        if stripped.startswith("A:") and name in line:
            raw = line.split("=", 1)[1].strip()
            quoted = re.search(r'="([^"]*)"', line)
            values.append(quoted.group(1) if quoted else raw)
    if not values:
        return None
    assert len(values) == 1, f"expected one {name} attribute"
    return values[0]


def _is_false(value: str | None) -> bool:
    if value == "false":
        return True
    encoded = re.fullmatch(r"\(type 0x12\)0x([0-9a-fA-F]+)", value or "")
    return encoded is not None and int(encoded.group(1), 16) == 0


def _is_true(value: str | None) -> bool:
    if value == "true":
        return True
    encoded = re.fullmatch(r"\(type 0x12\)0x([0-9a-fA-F]+)", value or "")
    return encoded is not None and int(encoded.group(1), 16) != 0


def _valid_phone_capture_types(value: str | None) -> bool:
    encoded = re.fullmatch(r"(?:\(type 0x11\))?0x([0-9a-fA-F]+)", value or "")
    if encoded:
        media_projection = 0x20
        short_service = 0x800
        return int(encoded.group(1), 16) in (media_projection, media_projection | short_service)
    names = {piece.strip() for piece in (value or "").split("|") if piece.strip()}
    return "mediaProjection" in names and names <= {"mediaProjection", "shortService"}


def _component_name(component) -> str:
    name = _attr(component, "name") or ""
    return "com.kaiser.rivet" + name if name.startswith(".") else name


def _attr(component, name: str) -> str | None:
    if isinstance(component, str):
        return _own_attribute(component, "android:" + name)
    return component.get(ANDROID + name)


def _children(component, tag: str):
    if isinstance(component, str):
        return _elements(component, tag)
    return component.findall(tag)


def _check_alarms(root, services, receivers):
    jobs = [node for node in services if _component_name(node) == ALARM_JOB]
    alarms = [node for node in receivers if _component_name(node) == ALARM_RECEIVER]
    runners = [node for node in services if _component_name(node) == ALARM_WAKE_SERVICE]
    assert len(jobs) == len(alarms) == len(runners) == 1, "require the alarm job, receiver, and runner"
    job, alarm, runner = jobs[0], alarms[0], runners[0]
    assert _is_true(_attr(job, "exported")) and _attr(job, "permission") == "android.permission.BIND_JOB_SERVICE", (
        "only JobScheduler may bind the alarm job")
    assert not _children(job, "intent-filter") and _attr(job, "foregroundServiceType") is None, (
        "the alarm job must be explicit and cannot run as a foreground service")
    assert _is_false(_attr(alarm, "exported")), "alarm receiver must be non-exported"
    assert _is_false(_attr(runner, "exported")) and not _children(runner, "intent-filter"), (
        "alarm wake service must be non-exported and explicit")
    runner_type = _attr(runner, "foregroundServiceType")
    assert runner_type in ("specialUse", "0x40000000", "(type 0x11)0x40000000"), "alarm wake service must use only specialUse"
    properties = _children(runner, "property")
    assert len(properties) == 1 and _attr(properties[0], "name") == "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" and (
        _attr(properties[0], "value") == "Visible execution of an alarm scheduled in a Rivet conversation."), (
        "alarm wake service has the wrong specialUse subtype")
    for component in (job, alarm, runner):
        for attr in ("process", "isolatedProcess", "externalService", "directBootAware", "enabled"):
            assert _attr(component, attr) is None, "unexpected alarm attribute: " + attr

    filters = _children(alarm, "intent-filter")
    assert len(filters) == 1 and not any(_children(filters[0], x) for x in ("category", "data")), (
        "expected a single unqualified alarm recovery filter")
    actions = [_attr(item, "name") for item in _children(filters[0], "action")]
    assert len(actions) == len(ALARM_ACTIONS) and set(actions) == ALARM_ACTIONS, "wrong alarm recovery actions"
    all_actions = _elements(root, "action") if isinstance(root, str) else root.iter("action")
    names = [_attr(item, "name") for item in all_actions]
    assert all(names.count(name) == 1 for name in ALARM_ACTIONS) and (
        "android.intent.action.LOCKED_BOOT_COMPLETED" not in names), "unexpected boot or clock filter"
    services.remove(job)
    services.remove(runner)
    receivers.remove(alarm)


def verify_apk_runtime_manifest(xmltree: str, permissions: set[str]) -> None:
    assert REQUIRED_PERMISSIONS <= permissions, "APK lacks foreground service permissions"
    assert permissions <= ALLOWED_PERMISSIONS, f"unexpected APK permissions: {sorted(permissions - ALLOWED_PERMISSIONS)}"
    assert not permissions & FORBIDDEN_PERMISSIONS, f"forbidden APK permissions: {sorted(permissions & FORBIDDEN_PERMISSIONS)}"

    services = _elements(xmltree, "service")
    receivers = _elements(xmltree, "receiver")
    _check_alarms(xmltree, services, receivers)
    matches = [service for service in services if EXPECTED_SERVICE in service]
    downloads = [service for service in services if MODEL_DOWNLOAD_SERVICE in service]
    assert len(matches) == 1 and len(downloads) == 1 and len(services) in (2, 3, 4), (
        "APK must declare only Rivet's process, model-download, phone-capture and Firefox-relay services")
    service = matches[0]
    download = downloads[0]
    optional = [item for item in services if item != service and item != download]
    seen_optional = set()
    for optional_service in optional:
        name = (_own_attribute(optional_service, "android:name") or "").strip('"')
        assert name in (PHONE_CAPTURE_SERVICE, FIREFOX_RELAY_SERVICE) and name not in seen_optional, (
            "only Rivet's process, model-download, phone-capture and Firefox-relay services may be present")
        seen_optional.add(name)
        assert _is_false(_own_attribute(optional_service, "android:exported")), (
            "optional services must be explicitly non-exported")
        if name == PHONE_CAPTURE_SERVICE:
            assert _valid_phone_capture_types(_own_attribute(optional_service, "foregroundServiceType")), (
                "phone capture service types must be mediaProjection or mediaProjection|shortService")
        else:
            relay_type = _own_attribute(optional_service, "foregroundServiceType") or ""
            encoded = re.search(r"0x([0-9a-fA-F]+)$", relay_type)
            relay_ok = int(encoded.group(1), 16) == 0x40000000 if encoded else relay_type == "specialUse"
            assert relay_ok, "Firefox relay service must use foregroundServiceType=specialUse"
            props = [item for item in _elements(optional_service, "property")
                     if "PROPERTY_SPECIAL_USE_FGS_SUBTYPE" in item]
            assert len(props) == 1 and "firefox" in (_attribute(props[0], "android:value") or "").lower() and (
                "loopback" in (_attribute(props[0], "android:value") or "").lower()), (
                "Firefox relay service must declare its specialUse subtype")
    assert _is_false(_attribute(download, "android:exported")), (
        "model download service must be explicitly non-exported")
    download_type = _attribute(download, "android:foregroundServiceType") or ""
    download_types = {piece.strip() for piece in download_type.split("|") if piece.strip()}
    encoded = re.search(r"0x([0-9a-fA-F]+)$", download_type)
    if encoded:
        download_ok = int(encoded.group(1), 16) == 0x00000001
    else:
        download_ok = download_types == {"dataSync"}
    assert download_ok, "model download service must use foregroundServiceType=dataSync"
    exported = _attribute(service, "android:exported")
    assert _is_false(exported), (
        f"process service must be explicitly non-exported (exported={exported!r})"
    )
    service_type = _attribute(service, "android:foregroundServiceType") or ""
    encoded = re.search(r"0x([0-9a-fA-F]+)$", service_type)
    if encoded:
        bits = int(encoded.group(1), 16)
        allowed = bits & ~(0x40000000 | 0x00000001) == 0 and bits & 0x40000000 != 0
    else:
        names = {piece.strip() for piece in service_type.split("|") if piece.strip()}
        allowed = "specialUse" in names and names <= {"specialUse", "dataSync"}
    assert allowed, "process service must use foregroundServiceType=specialUse or specialUse|dataSync"
    properties = _elements(service, "property")
    subtype = [item for item in properties if "PROPERTY_SPECIAL_USE_FGS_SUBTYPE" in item]
    assert len(subtype) == 1, "specialUse service must declare its subtype"
    value = _attribute(subtype[0], "android:value") or ""
    assert "loopback-only preview" in value.lower(), "specialUse subtype must describe local preview use"
    providers = _elements(xmltree, "provider")
    profile = [item for item in receivers if _own_attribute(item, "android:name") == EXISTING_PROFILE_RECEIVER]
    callbacks = [item for item in receivers if _own_attribute(item, "android:name") == TERMUX_RECEIVER]
    assert len(profile) == 1 and len(callbacks) <= 1 and len(receivers) == len(profile) + len(callbacks), (
        "only the existing AndroidX profile receiver and private Termux callback may be present"
    )
    assert _own_attribute(profile[0], "android:permission") == "android.permission.DUMP"
    for callback in callbacks:
        assert _is_false(_own_attribute(callback, "android:exported")) and not _elements(callback, "intent-filter"), (
            "the Termux callback must be private and explicit")
    assert len(providers) in (1, 2, 3, 4), (
        "providers are limited to the AndroidX startup, FileProvider, browser upload and Shizuku providers"
    )
    startup = [provider for provider in providers if EXISTING_STARTUP_PROVIDER in provider]
    assert len(startup) == 1, (
        "only the existing AndroidX startup provider may be present"
    )
    optional = [provider for provider in providers if provider != startup[0]]
    file_providers = [provider for provider in optional
                      if (_own_attribute(provider, "android:name") or "").strip('"') == FILE_PROVIDER]
    upload_providers = [provider for provider in optional
                        if (_own_attribute(provider, "android:name") or "").strip('"').endswith(
                            "browser.BrowserUploadProvider")]
    shizuku_providers = [provider for provider in optional
                         if (_own_attribute(provider, "android:name") or "").strip('"') == SHIZUKU_PROVIDER]
    assert len(file_providers) + len(upload_providers) + len(shizuku_providers) == len(optional), (
        "providers are limited to the AndroidX startup, FileProvider, browser upload and Shizuku providers")
    for shizuku_provider in shizuku_providers:
        assert _is_true(_own_attribute(shizuku_provider, "android:exported")), (
            "Shizuku provider must be exported for the Shizuku server")
        assert _is_false(_own_attribute(shizuku_provider, "android:multiprocess")), (
            "Shizuku provider must set multiprocess=false")
        assert _own_attribute(shizuku_provider, "android:permission") == SHIZUKU_PROVIDER_PERMISSION, (
            "Shizuku provider must require INTERACT_ACROSS_USERS_FULL")
        assert (_own_attribute(shizuku_provider, "android:authorities") or "").strip('"').endswith(
            SHIZUKU_AUTHORITY_SUFFIX), "Shizuku provider authorities must end with .shizuku"
    for file_provider in file_providers:
        exported = _own_attribute(file_provider, "android:exported")
        assert _is_false(exported), "AndroidX FileProvider must be non-exported"
        assert _is_true(_own_attribute(file_provider, "android:grantUriPermissions")), (
            "AndroidX FileProvider must set grantUriPermissions=true")
        authorities = (_own_attribute(file_provider, "android:authorities") or "").strip('"')
        assert authorities.endswith(SHARED_FILES_SUFFIX), (
            "AndroidX FileProvider authorities must end with .shared-files")
    for upload_provider in upload_providers:
        assert _is_false(_own_attribute(upload_provider, "android:exported")), (
            "browser upload provider must be non-exported")
        assert _is_false(_own_attribute(upload_provider, "android:grantUriPermissions")), (
            "browser upload provider must set grantUriPermissions=false")
        authorities = (_own_attribute(upload_provider, "android:authorities") or "").strip('"')
        assert authorities.endswith(BROWSER_UPLOADS_SUFFIX), (
            "browser upload provider authorities must end with .browser-uploads")
    queries = _elements(xmltree, "queries")
    assert len(queries) <= 1, "only one queries block may be present"
    packages = [(_own_attribute(item, "android:name") or "").strip('"')
                for item in (_elements(queries[0], "package") if queries else [])]
    assert len(packages) == 2 and set(packages) == {TERMUX_PACKAGE, SHIZUKU_PACKAGE}, (
        "queries must name exactly Termux and Shizuku")


def verify_release_runtime_manifest(manifest_xml: str) -> None:
    try:
        manifest = ElementTree.fromstring(manifest_xml)
    except ElementTree.ParseError as error:
        raise AssertionError("invalid release merged manifest") from error
    exact = [node for node in manifest if node.get(ANDROID + "name") == "android.permission.SCHEDULE_EXACT_ALARM"]
    assert len(exact) == 1 and exact[0].tag == "uses-permission" and len(exact[0].attrib) == 1, (
        "expected one special-access alarm declaration")
    permissions = {node.get(ANDROID + "name") for node in manifest
                   if node.tag in ("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m")}
    assert REQUIRED_PERMISSIONS <= permissions, "release merged manifest lacks foreground service permissions"
    assert permissions <= ALLOWED_PERMISSIONS, f"unexpected release permissions: {sorted(permissions - ALLOWED_PERMISSIONS)}"
    assert not permissions & FORBIDDEN_PERMISSIONS, f"forbidden release permissions: {sorted(permissions & FORBIDDEN_PERMISSIONS)}"

    application = manifest.find("application")
    assert application is not None
    services = application.findall("service")
    receivers = application.findall("receiver")
    _check_alarms(manifest, services, receivers)
    assert len(services) in (2, 3, 4), (
        "release must declare only Rivet's process, model-download, phone-capture and Firefox-relay services")
    service = next((item for item in services if item.get(ANDROID + "name", "").endswith(
        ".runtime.PersistentProcessService")), None)
    assert service is not None, "release process service identity changed"
    download = next((item for item in services if item.get(ANDROID + "name", "").endswith(
        ".local.ModelDownloadService")), None)
    assert download is not None and download.get(ANDROID + "exported") == "false", (
        "release model-download service must be non-exported")
    assert download.get(ANDROID + "foregroundServiceType") == "dataSync", (
        "release model-download service must use dataSync")
    optional = [item for item in services if item is not service and item is not download]
    seen_optional = set()
    for optional_service in optional:
        name = optional_service.get(ANDROID + "name", "")
        assert name in (
            PHONE_CAPTURE_SERVICE, ".ui.phone.PhoneCaptureService",
            FIREFOX_RELAY_SERVICE, ".browser.FirefoxRelayService") and name not in seen_optional, (
            "release may declare only Rivet's process, model-download, phone-capture and Firefox-relay services")
        seen_optional.add(name)
        assert optional_service.get(ANDROID + "exported") == "false", (
            "release optional services must be non-exported")
        if name in (PHONE_CAPTURE_SERVICE, ".ui.phone.PhoneCaptureService"):
            assert _valid_phone_capture_types(optional_service.get(ANDROID + "foregroundServiceType")), (
                "release phone capture service types must be mediaProjection or mediaProjection|shortService")
        else:
            assert optional_service.get(ANDROID + "foregroundServiceType") == "specialUse", (
                "release Firefox relay service must use specialUse")
            props = [node for node in optional_service.findall("property")
                     if node.get(ANDROID + "name") == "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"]
            assert len(props) == 1 and "firefox" in props[0].get(ANDROID + "value", "").lower() and (
                "loopback" in props[0].get(ANDROID + "value", "").lower()), (
                "release Firefox relay service must declare its specialUse subtype")
    assert service.get(ANDROID + "exported") == "false", "release process service must be non-exported"
    release_type = service.get(ANDROID + "foregroundServiceType") or ""
    release_types = {piece.strip() for piece in release_type.split("|") if piece.strip()}
    assert release_types and release_types <= {"specialUse", "dataSync"} and "specialUse" in release_types, (
        "release process service must use specialUse or specialUse|dataSync"
    )
    subtypes = [node for node in service.findall("property")
                if node.get(ANDROID + "name") == "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"]
    assert len(subtypes) == 1 and "loopback-only preview" in subtypes[0].get(ANDROID + "value", "").lower(), (
        "release specialUse subtype must describe local preview use"
    )
    providers = application.findall("provider")
    profile = [item for item in receivers if item.get(ANDROID + "name") == EXISTING_PROFILE_RECEIVER]
    callbacks = [item for item in receivers if item.get(ANDROID + "name") in (
        TERMUX_RECEIVER, ".runtime.TermuxResultReceiver")]
    assert len(profile) == 1 and len(callbacks) <= 1 and len(receivers) == len(profile) + len(callbacks), (
        "release may contain only the existing AndroidX profile receiver and private Termux callback")
    assert profile[0].get(ANDROID + "permission") == "android.permission.DUMP"
    for callback in callbacks:
        assert callback.get(ANDROID + "exported") == "false" and callback.find("intent-filter") is None, (
            "the Termux callback must be private and explicit")
    assert len(providers) in (1, 2, 3, 4), (
        "release providers are limited to the AndroidX startup, FileProvider, browser upload and Shizuku providers")
    startup = [provider for provider in providers if provider.get(ANDROID + "name", "").endswith(
        ".startup.InitializationProvider")]
    assert len(startup) == 1, (
        "release may contain only the existing AndroidX startup provider")
    optional = [provider for provider in providers if provider is not startup[0]]
    file_providers = [provider for provider in optional
                      if provider.get(ANDROID + "name") == FILE_PROVIDER]
    upload_providers = [provider for provider in optional
                        if (provider.get(ANDROID + "name") or "").endswith(
                            "browser.BrowserUploadProvider")]
    shizuku_providers = [provider for provider in optional
                         if provider.get(ANDROID + "name") == SHIZUKU_PROVIDER]
    assert len(file_providers) + len(upload_providers) + len(shizuku_providers) == len(optional), (
        "release providers are limited to the AndroidX startup, FileProvider, browser upload and Shizuku providers")
    for shizuku_provider in shizuku_providers:
        assert shizuku_provider.get(ANDROID + "exported") == "true", (
            "release Shizuku provider must be exported for the Shizuku server")
        assert shizuku_provider.get(ANDROID + "multiprocess") == "false", (
            "release Shizuku provider must set multiprocess=false")
        assert shizuku_provider.get(ANDROID + "permission") == SHIZUKU_PROVIDER_PERMISSION, (
            "release Shizuku provider must require INTERACT_ACROSS_USERS_FULL")
        assert (shizuku_provider.get(ANDROID + "authorities") or "").endswith(
            SHIZUKU_AUTHORITY_SUFFIX), "release Shizuku provider authorities must end with .shizuku"
    for file_provider in file_providers:
        assert file_provider.get(ANDROID + "exported") == "false", (
            "release AndroidX FileProvider must be non-exported")
        assert file_provider.get(ANDROID + "grantUriPermissions") == "true", (
            "release AndroidX FileProvider must set grantUriPermissions=true")
        assert (file_provider.get(ANDROID + "authorities") or "").endswith(SHARED_FILES_SUFFIX), (
            "release AndroidX FileProvider authorities must end with .shared-files")
    for upload_provider in upload_providers:
        assert upload_provider.get(ANDROID + "exported") == "false", (
            "release browser upload provider must be non-exported")
        assert upload_provider.get(ANDROID + "grantUriPermissions") == "false", (
            "release browser upload provider must set grantUriPermissions=false")
        assert (upload_provider.get(ANDROID + "authorities") or "").endswith(BROWSER_UPLOADS_SUFFIX), (
            "release browser upload provider authorities must end with .browser-uploads")
    queries = manifest.findall("queries")
    assert len(queries) <= 1, "release may contain only one queries block"
    packages = [node.get(ANDROID + "name")
                for node in (queries[0].findall("package") if queries else [])]
    assert len(packages) == 2 and set(packages) == {TERMUX_PACKAGE, SHIZUKU_PACKAGE}, (
        "release queries must name exactly Termux and Shizuku")
