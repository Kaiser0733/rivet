import unittest
from pathlib import Path

from runtime_manifest import (
    ALLOWED_PERMISSIONS,
    verify_apk_runtime_manifest,
    verify_release_runtime_manifest,
)


DEBUG_ALARM = """    E: service
      A: android:name(0x01010003)="com.kaiser.rivet.alarm.ModelAlarmJob"
      A: android:permission(0x01010006)="android.permission.BIND_JOB_SERVICE"
      A: android:exported(0x01010010)=(type 0x12)0xffffffff
    E: service
      A: android:name(0x01010003)="com.kaiser.rivet.alarm.AlarmWakeService"
      A: android:exported(0x01010010)=(type 0x12)0x00000000
      A: android:foregroundServiceType(0x010105e9)=(type 0x11)0x40000000
      E: property
        A: android:name(0x01010003)="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
        A: android:value(0x01010024)="Visible execution of an alarm scheduled in a Rivet conversation."
    E: receiver
      A: android:name(0x01010003)="com.kaiser.rivet.alarm.ModelAlarmReceiver"
      A: android:exported(0x01010010)=(type 0x12)0x00000000
      E: intent-filter
        E: action
          A: android:name(0x01010003)="android.intent.action.BOOT_COMPLETED"
        E: action
          A: android:name(0x01010003)="android.intent.action.MY_PACKAGE_REPLACED"
        E: action
          A: android:name(0x01010003)="android.intent.action.TIME_SET"
        E: action
          A: android:name(0x01010003)="android.intent.action.TIMEZONE_CHANGED"
        E: action
          A: android:name(0x01010003)="android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
"""

DEBUG_TREE = """
E: manifest
  E: uses-permission
    A: android:name(0x01010003)="android.permission.INTERNET"
  E: application
    E: activity
      A: android:name(0x01010003)="com.kaiser.rivet.MainActivity"
    E: service
      A: android:name(0x01010003)="com.kaiser.rivet.runtime.PersistentProcessService"
      A: android:exported(0x01010010)=(type 0x12)0x00000000
      A: android:foregroundServiceType(0x010105e9)=(type 0x11)0x40000000
      E: property
        A: android:name(0x01010003)="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
        A: android:value(0x01010024)="User-visible loopback-only preview server for a selected project in the external browser."
    E: service
      A: android:name(0x01010003)="com.kaiser.rivet.local.ModelDownloadService"
      A: android:exported(0x01010010)=(type 0x12)0x00000000
      A: android:foregroundServiceType(0x010105e9)=(type 0x11)0x00000001
    E: provider
      A: android:name(0x01010003)="androidx.startup.InitializationProvider"
      A: android:exported(0x01010010)=(type 0x12)0x00000000
    E: receiver
      A: android:name(0x01010003)="androidx.profileinstaller.ProfileInstallReceiver"
      A: android:permission(0x01010006)="android.permission.DUMP"
      A: android:exported(0x01010010)=(type 0x12)0xffffffff
""" + DEBUG_ALARM

RELEASE_MANIFEST = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="com.kaiser.rivet.browser.permission.BRIDGE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
    <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <application>
        <service android:name=".alarm.ModelAlarmJob" android:exported="true"
            android:permission="android.permission.BIND_JOB_SERVICE" />
        <service android:name=".alarm.AlarmWakeService"
            android:exported="false" android:foregroundServiceType="specialUse">
            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="Visible execution of an alarm scheduled in a Rivet conversation." />
        </service>
        <receiver android:name=".alarm.ModelAlarmReceiver" android:exported="false">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
                <action android:name="android.intent.action.TIME_SET" />
                <action android:name="android.intent.action.TIMEZONE_CHANGED" />
                <action android:name="android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" />
            </intent-filter>
        </receiver>
        <activity android:name=".MainActivity" android:exported="true" />
        <service android:name=".runtime.PersistentProcessService" android:exported="false"
            android:foregroundServiceType="specialUse">
            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="User-visible loopback-only preview server in Rivet." />
        </service>
        <service android:name=".local.ModelDownloadService" android:exported="false"
            android:foregroundServiceType="dataSync" />
        <provider android:name="androidx.startup.InitializationProvider" android:exported="false" />
        <receiver android:name="androidx.profileinstaller.ProfileInstallReceiver"
            android:permission="android.permission.DUMP" android:exported="true" />
    </application>
</manifest>"""

DEBUG_FILE_PROVIDER = """    E: provider
      A: android:name(0x01010003)="androidx.core.content.FileProvider" (Raw: "androidx.core.content.FileProvider")
      A: android:exported(0x01010010)=(type 0x12)0x00000000
      A: android:grantUriPermissions(0x0101001b)=(type 0x12)0xffffffff
      A: android:authorities(0x01010018)="com.kaiser.rivet.shared-files" (Raw: "com.kaiser.rivet.shared-files")
"""

DEBUG_FILE_PROVIDER_WITH_METADATA = """    E: provider
      A: android:name(0x01010003)="androidx.core.content.FileProvider" (Raw: "androidx.core.content.FileProvider")
      A: android:exported(0x01010010)=(type 0x12)0x00000000
      A: android:grantUriPermissions(0x0101001b)=(type 0x12)0xffffffff
      A: android:authorities(0x01010018)="com.kaiser.rivet.shared-files" (Raw: "com.kaiser.rivet.shared-files")
      E: meta-data
        A: android:name(0x01010003)="android.support.FILE_PROVIDER_PATHS" (Raw: "android.support.FILE_PROVIDER_PATHS")
        A: android:resource(0x01010025)=@xml/shared_file_paths (Raw: "@xml/shared_file_paths")
"""

DEBUG_BROWSER_UPLOAD_PROVIDER = """    E: provider
      A: android:name(0x01010003)=".browser.BrowserUploadProvider" (Raw: ".browser.BrowserUploadProvider")
      A: android:exported(0x01010010)=(type 0x12)0x00000000
      A: android:grantUriPermissions(0x0101001b)=(type 0x12)0x00000000
      A: android:authorities(0x01010018)="com.kaiser.rivet.browser-uploads" (Raw: "com.kaiser.rivet.browser-uploads")
"""

RELEASE_STARTUP_PROVIDER = (
    '        <provider android:name="androidx.startup.InitializationProvider" android:exported="false" />'
)
RELEASE_FILE_PROVIDER = """        <provider android:name="androidx.core.content.FileProvider"
            android:exported="false" android:grantUriPermissions="true"
            android:authorities="com.kaiser.rivet.shared-files" />"""
RELEASE_BROWSER_UPLOAD_PROVIDER = """        <provider android:name=".browser.BrowserUploadProvider"
            android:exported="false" android:grantUriPermissions="false"
            android:authorities="com.kaiser.rivet.browser-uploads" />"""


def release_with_providers(*providers: str) -> str:
    return RELEASE_MANIFEST.replace(
        RELEASE_STARTUP_PROVIDER,
        RELEASE_STARTUP_PROVIDER + "\n" + "\n".join(providers))


def release_with_provider(provider: str) -> str:
    return RELEASE_MANIFEST.replace(
        RELEASE_STARTUP_PROVIDER, RELEASE_STARTUP_PROVIDER + "\n" + provider)


DEBUG_PHONE_CAPTURE_SERVICE = """    E: service
      A: android:name(0x01010003)="com.kaiser.rivet.ui.phone.PhoneCaptureService"
      A: android:exported(0x01010010)=(type 0x12)0x00000000
      A: android:foregroundServiceType(0x010105e9)=(type 0x11)0x00000020
"""

RELEASE_PHONE_CAPTURE_SERVICE = """        <service android:name=".ui.phone.PhoneCaptureService"
            android:exported="false" android:foregroundServiceType="mediaProjection" />"""

DEBUG_SHIZUKU_PROVIDER = """    E: provider
      A: android:name(0x01010003)="rikka.shizuku.ShizukuProvider"
      A: android:authorities(0x01010018)="com.kaiser.rivet.shizuku"
      A: android:enabled(0x0101000e)=(type 0x12)0xffffffff
      A: android:exported(0x01010010)=(type 0x12)0xffffffff
      A: android:multiprocess(0x01010013)=(type 0x12)0x00000000
      A: android:permission(0x01010006)="android.permission.INTERACT_ACROSS_USERS_FULL"
"""

RELEASE_SHIZUKU_PROVIDER = """        <provider android:name="rikka.shizuku.ShizukuProvider"
            android:authorities="com.kaiser.rivet.shizuku"
            android:enabled="true" android:exported="true" android:multiprocess="false"
            android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />"""

RELEASE_PHONE_PERMISSIONS = (
    '    <uses-permission android:name="com.termux.permission.RUN_COMMAND" />\n'
    '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />'
)

DEBUG_QUERIES = """  E: queries
    E: intent
      E: action
        A: android:name(0x01010003)="android.intent.action.VIEW" (Raw: "android.intent.action.VIEW")
    E: package
      A: android:name(0x01010003)="com.kaiser.rivet.browser" (Raw: "com.kaiser.rivet.browser")
    E: package
      A: android:name(0x01010003)="com.termux" (Raw: "com.termux")
    E: package
      A: android:name(0x01010003)="moe.shizuku.privileged.api" (Raw: "moe.shizuku.privileged.api")
"""

RELEASE_QUERIES = """    <queries>
        <intent>
            <action android:name="android.intent.action.VIEW" />
            <data android:mimeType="*/*" />
        </intent>
        <package android:name="com.kaiser.rivet.browser" />
        <package android:name="com.termux" />
        <package android:name="moe.shizuku.privileged.api" />
    </queries>"""

DEBUG_TREE = DEBUG_TREE.replace("  E: application", DEBUG_QUERIES + "  E: application")
RELEASE_MANIFEST = RELEASE_MANIFEST.replace("<application>", RELEASE_QUERIES + "\n    <application>")


def release_with_queries(queries: str) -> str:
    return RELEASE_MANIFEST.replace(RELEASE_QUERIES, queries)


def release_with_capture(service: str) -> str:
    return RELEASE_MANIFEST.replace(
        RELEASE_STARTUP_PROVIDER, service + "\n" + RELEASE_STARTUP_PROVIDER)


def release_with_phone_permissions() -> str:
    return RELEASE_MANIFEST.replace(
        "<application>", RELEASE_PHONE_PERMISSIONS + "\n    <application>")


class RuntimeManifestTest(unittest.TestCase):
    def test_debug_apk_has_nonexported_special_use_process_service(self):
        verify_apk_runtime_manifest(DEBUG_TREE, ALLOWED_PERMISSIONS)

    def test_debug_apk_rejects_missing_or_unexpected_permission(self):
        with self.assertRaisesRegex(AssertionError, "lacks foreground service"):
            verify_apk_runtime_manifest(DEBUG_TREE, {"android.permission.INTERNET"})
        with self.assertRaisesRegex(AssertionError, "unexpected APK permissions"):
            verify_apk_runtime_manifest(DEBUG_TREE,
                ALLOWED_PERMISSIONS | {"android.permission.MANAGE_EXTERNAL_STORAGE"})

    def test_debug_apk_rejects_exported_or_wrong_type_service(self):
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_apk_runtime_manifest(DEBUG_TREE.replace("0x00000000", "0xffffffff"), ALLOWED_PERMISSIONS)
        with self.assertRaisesRegex(AssertionError, "specialUse"):
            verify_apk_runtime_manifest(DEBUG_TREE.replace("0x40000000", "0x00000003"), ALLOWED_PERMISSIONS)

    def test_debug_apk_accepts_unpadded_false_but_requires_explicit_visibility(self):
        verify_apk_runtime_manifest(DEBUG_TREE.replace("0x00000000", "0x0"), ALLOWED_PERMISSIONS)
        without_exported = DEBUG_TREE.replace(
            "      A: android:exported(0x01010010)=(type 0x12)0x00000000\n", "", 1)
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_apk_runtime_manifest(without_exported, ALLOWED_PERMISSIONS)
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_apk_runtime_manifest(DEBUG_TREE.replace("0x00000000", "0x1"), ALLOWED_PERMISSIONS)

    def test_debug_apk_requires_subtype_and_rejects_other_boot_receivers(self):
        with self.assertRaisesRegex(AssertionError, "subtype"):
            verify_apk_runtime_manifest(DEBUG_TREE.replace("E: property", "E: metadata"), ALLOWED_PERMISSIONS)
        with self.assertRaisesRegex(AssertionError, "boot"):
            verify_apk_runtime_manifest(DEBUG_TREE.replace('    E: provider', '      E: intent-filter\n        E: action\n'
                '          A: android:name(0x01010003)="android.intent.action.BOOT_COMPLETED"\n    E: provider'), ALLOWED_PERMISSIONS)

    def test_debug_apk_rejects_unexpected_receiver_or_provider(self):
        extra_receiver = '    E: receiver\n      A: android:name(0x01010003)="example.UnexpectedReceiver"\n'
        with self.assertRaisesRegex(AssertionError, "only the existing AndroidX profile receiver"):
            verify_apk_runtime_manifest(DEBUG_TREE + extra_receiver,
                ALLOWED_PERMISSIONS)
        extra_provider = '    E: provider\n      A: android:name(0x01010003)="example.UnexpectedProvider"\n'
        with self.assertRaisesRegex(AssertionError, "startup, FileProvider, browser upload and Shizuku"):
            verify_apk_runtime_manifest(DEBUG_TREE + extra_provider,
                ALLOWED_PERMISSIONS)

    def test_release_merged_manifest_has_same_service_boundary(self):
        verify_release_runtime_manifest(RELEASE_MANIFEST)

    def test_release_merged_manifest_rejects_service_or_permission_regression(self):
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_release_runtime_manifest(RELEASE_MANIFEST.replace('android:exported="false"',
                'android:exported="true"'))
        with self.assertRaisesRegex(AssertionError, "specialUse"):
            verify_release_runtime_manifest(RELEASE_MANIFEST.replace('foregroundServiceType="specialUse"',
                'foregroundServiceType="dataSync"'))
        with self.assertRaisesRegex(AssertionError, "unexpected release permissions"):
            verify_release_runtime_manifest(RELEASE_MANIFEST.replace("<application>",
                '<uses-permission android:name="android.permission.CAMERA" /><application>'))

    def test_debug_apk_allows_locked_down_file_provider(self):
        verify_apk_runtime_manifest(DEBUG_TREE + DEBUG_FILE_PROVIDER, ALLOWED_PERMISSIONS)

    def test_debug_apk_allows_file_provider_with_nested_metadata(self):
        verify_apk_runtime_manifest(
            DEBUG_TREE + DEBUG_FILE_PROVIDER_WITH_METADATA, ALLOWED_PERMISSIONS)

    def test_debug_apk_allows_locked_down_browser_upload_provider(self):
        verify_apk_runtime_manifest(
            DEBUG_TREE + DEBUG_FILE_PROVIDER + DEBUG_BROWSER_UPLOAD_PROVIDER, ALLOWED_PERMISSIONS)

    def test_debug_apk_rejects_browser_upload_provider_regressions(self):
        exported = DEBUG_BROWSER_UPLOAD_PROVIDER.replace(
            'A: android:exported(0x01010010)=(type 0x12)0x00000000',
            'A: android:exported(0x01010010)=(type 0x12)0xffffffff')
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_apk_runtime_manifest(
                DEBUG_TREE + DEBUG_FILE_PROVIDER + exported, ALLOWED_PERMISSIONS)

        wrong_authority = DEBUG_BROWSER_UPLOAD_PROVIDER.replace(
            ".browser-uploads", ".other-uploads")
        with self.assertRaisesRegex(AssertionError, "authorities"):
            verify_apk_runtime_manifest(
                DEBUG_TREE + DEBUG_FILE_PROVIDER + wrong_authority, ALLOWED_PERMISSIONS)

        grant_true = DEBUG_BROWSER_UPLOAD_PROVIDER.replace(
            'A: android:grantUriPermissions(0x0101001b)=(type 0x12)0x00000000',
            'A: android:grantUriPermissions(0x0101001b)=(type 0x12)0xffffffff')
        with self.assertRaisesRegex(AssertionError, "grantUriPermissions"):
            verify_apk_runtime_manifest(
                DEBUG_TREE + DEBUG_FILE_PROVIDER + grant_true, ALLOWED_PERMISSIONS)

        no_grant = DEBUG_BROWSER_UPLOAD_PROVIDER.replace(
            '      A: android:grantUriPermissions(0x0101001b)=(type 0x12)0x00000000\n', "")
        with self.assertRaisesRegex(AssertionError, "grantUriPermissions"):
            verify_apk_runtime_manifest(
                DEBUG_TREE + DEBUG_FILE_PROVIDER + no_grant, ALLOWED_PERMISSIONS)

    def test_debug_apk_rejects_file_provider_property_regressions(self):
        exported = DEBUG_FILE_PROVIDER_WITH_METADATA.replace(
            'A: android:exported(0x01010010)=(type 0x12)0x00000000',
            'A: android:exported(0x01010010)=(type 0x12)0xffffffff')
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_apk_runtime_manifest(DEBUG_TREE + exported, ALLOWED_PERMISSIONS)

        wrong_authority = DEBUG_FILE_PROVIDER_WITH_METADATA.replace(".shared-files", ".other-files")
        with self.assertRaisesRegex(AssertionError, "authorities"):
            verify_apk_runtime_manifest(DEBUG_TREE + wrong_authority, ALLOWED_PERMISSIONS)

        grant_false = DEBUG_FILE_PROVIDER_WITH_METADATA.replace(
            'A: android:grantUriPermissions(0x0101001b)=(type 0x12)0xffffffff',
            'A: android:grantUriPermissions(0x0101001b)=(type 0x12)0x00000000')
        with self.assertRaisesRegex(AssertionError, "grantUriPermissions"):
            verify_apk_runtime_manifest(DEBUG_TREE + grant_false, ALLOWED_PERMISSIONS)

        no_grant = DEBUG_FILE_PROVIDER_WITH_METADATA.replace(
            '      A: android:grantUriPermissions(0x0101001b)=(type 0x12)0xffffffff\n', "")
        with self.assertRaisesRegex(AssertionError, "grantUriPermissions"):
            verify_apk_runtime_manifest(DEBUG_TREE + no_grant, ALLOWED_PERMISSIONS)

    def test_release_merged_manifest_allows_locked_down_file_provider(self):
        verify_release_runtime_manifest(release_with_provider(RELEASE_FILE_PROVIDER))

    def test_release_merged_manifest_rejects_file_provider_property_regressions(self):
        exported = RELEASE_FILE_PROVIDER.replace('android:exported="false"', 'android:exported="true"')
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_release_runtime_manifest(release_with_provider(exported))

        wrong_authority = RELEASE_FILE_PROVIDER.replace(".shared-files", ".other-files")
        with self.assertRaisesRegex(AssertionError, "authorities"):
            verify_release_runtime_manifest(release_with_provider(wrong_authority))

        grant_false = RELEASE_FILE_PROVIDER.replace(
            'android:grantUriPermissions="true"', 'android:grantUriPermissions="false"')
        with self.assertRaisesRegex(AssertionError, "grantUriPermissions"):
            verify_release_runtime_manifest(release_with_provider(grant_false))

        no_grant = RELEASE_FILE_PROVIDER.replace(' android:grantUriPermissions="true"', "")
        with self.assertRaisesRegex(AssertionError, "grantUriPermissions"):
            verify_release_runtime_manifest(release_with_provider(no_grant))

    def test_release_merged_manifest_allows_locked_down_browser_upload_provider(self):
        verify_release_runtime_manifest(
            release_with_providers(RELEASE_FILE_PROVIDER, RELEASE_BROWSER_UPLOAD_PROVIDER))

    def test_release_merged_manifest_rejects_browser_upload_provider_regressions(self):
        exported = RELEASE_BROWSER_UPLOAD_PROVIDER.replace(
            'android:exported="false"', 'android:exported="true"')
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_release_runtime_manifest(
                release_with_providers(RELEASE_FILE_PROVIDER, exported))

        wrong_authority = RELEASE_BROWSER_UPLOAD_PROVIDER.replace(
            ".browser-uploads", ".other-uploads")
        with self.assertRaisesRegex(AssertionError, "authorities"):
            verify_release_runtime_manifest(
                release_with_providers(RELEASE_FILE_PROVIDER, wrong_authority))

        grant_true = RELEASE_BROWSER_UPLOAD_PROVIDER.replace(
            'android:grantUriPermissions="false"', 'android:grantUriPermissions="true"')
        with self.assertRaisesRegex(AssertionError, "grantUriPermissions"):
            verify_release_runtime_manifest(
                release_with_providers(RELEASE_FILE_PROVIDER, grant_true))

        no_grant = RELEASE_BROWSER_UPLOAD_PROVIDER.replace(
            ' android:grantUriPermissions="false"', "")
        with self.assertRaisesRegex(AssertionError, "grantUriPermissions"):
            verify_release_runtime_manifest(
                release_with_providers(RELEASE_FILE_PROVIDER, no_grant))

    def test_debug_apk_allows_phone_projection_and_termux_permissions(self):
        self.assertIn("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION", ALLOWED_PERMISSIONS)
        self.assertIn("com.termux.permission.RUN_COMMAND", ALLOWED_PERMISSIONS)
        verify_apk_runtime_manifest(DEBUG_TREE, ALLOWED_PERMISSIONS)

    def test_debug_apk_rejects_third_unexpected_permission(self):
        with self.assertRaisesRegex(AssertionError, "unexpected APK permissions"):
            verify_apk_runtime_manifest(DEBUG_TREE,
                ALLOWED_PERMISSIONS | {"android.permission.CAMERA"})

    def test_verify_apk_permission_gate_uses_the_shared_allowlist(self):
        source = (Path(__file__).resolve().parent / "verify_apk.py").read_text()
        self.assertIn("requested <= ALLOWED_PERMISSIONS", source)
        self.assertNotIn("allowed_permissions = {", source)

    def test_release_merged_manifest_allows_phone_permissions(self):
        verify_release_runtime_manifest(release_with_phone_permissions())

    def test_release_merged_manifest_rejects_third_unexpected_permission(self):
        extra = '<uses-permission android:name="android.permission.CAMERA" />'
        with self.assertRaisesRegex(AssertionError, "unexpected release permissions"):
            verify_release_runtime_manifest(release_with_phone_permissions().replace(
                "<application>", extra + "<application>"))

    def test_debug_apk_allows_locked_down_phone_capture_service(self):
        verify_apk_runtime_manifest(DEBUG_TREE + DEBUG_PHONE_CAPTURE_SERVICE, ALLOWED_PERMISSIONS)

    def test_debug_apk_allows_projection_with_short_service(self):
        for value in ('(type 0x11)0x00000820', '"shortService|mediaProjection"'):
            with self.subTest(value=value):
                capture = DEBUG_PHONE_CAPTURE_SERVICE.replace('(type 0x11)0x00000020', value)
                verify_apk_runtime_manifest(DEBUG_TREE + capture, ALLOWED_PERMISSIONS)

    def test_debug_apk_rejects_phone_capture_service_regressions(self):
        exported = DEBUG_PHONE_CAPTURE_SERVICE.replace(
            "A: android:exported(0x01010010)=(type 0x12)0x00000000",
            "A: android:exported(0x01010010)=(type 0x12)0xffffffff")
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_apk_runtime_manifest(DEBUG_TREE + exported, ALLOWED_PERMISSIONS)

        for mask in ("0x00000021", "0x00000800", "0x00000821"):
            with self.subTest(mask=mask):
                wrong_type = DEBUG_PHONE_CAPTURE_SERVICE.replace("0x00000020", mask)
                with self.assertRaisesRegex(AssertionError, "mediaProjection"):
                    verify_apk_runtime_manifest(DEBUG_TREE + wrong_type, ALLOWED_PERMISSIONS)

        wrong_name = DEBUG_PHONE_CAPTURE_SERVICE.replace(
            "com.kaiser.rivet.ui.phone.PhoneCaptureService", "example.UnexpectedCaptureService")
        with self.assertRaisesRegex(AssertionError, "phone-capture services"):
            verify_apk_runtime_manifest(DEBUG_TREE + wrong_name, ALLOWED_PERMISSIONS)

    def test_debug_apk_rejects_unexpected_third_service(self):
        extra = '    E: service\n      A: android:name(0x01010003)="example.UnexpectedService"\n'
        with self.assertRaisesRegex(AssertionError, "phone-capture services"):
            verify_apk_runtime_manifest(DEBUG_TREE + extra, ALLOWED_PERMISSIONS)

    def test_release_merged_manifest_allows_locked_down_phone_capture_service(self):
        verify_release_runtime_manifest(release_with_capture(RELEASE_PHONE_CAPTURE_SERVICE))

    def test_release_merged_manifest_allows_projection_with_short_service(self):
        capture = RELEASE_PHONE_CAPTURE_SERVICE.replace("mediaProjection", "mediaProjection|shortService")
        verify_release_runtime_manifest(release_with_capture(capture))

    def test_release_merged_manifest_allows_full_phone_surface(self):
        manifest = release_with_capture(RELEASE_PHONE_CAPTURE_SERVICE).replace(
            "<application>", RELEASE_PHONE_PERMISSIONS + "\n    <application>")
        verify_release_runtime_manifest(manifest)

    def test_release_merged_manifest_rejects_phone_capture_service_regressions(self):
        exported = RELEASE_PHONE_CAPTURE_SERVICE.replace(
            'android:exported="false"', 'android:exported="true"')
        with self.assertRaisesRegex(AssertionError, "non-exported"):
            verify_release_runtime_manifest(release_with_capture(exported))

        for value in ("dataSync", "shortService", "mediaProjection|shortService|dataSync"):
            with self.subTest(value=value):
                wrong_type = RELEASE_PHONE_CAPTURE_SERVICE.replace("mediaProjection", value)
                with self.assertRaisesRegex(AssertionError, "mediaProjection"):
                    verify_release_runtime_manifest(release_with_capture(wrong_type))

        wrong_name = RELEASE_PHONE_CAPTURE_SERVICE.replace(
            '.ui.phone.PhoneCaptureService', '.ui.phone.OtherCaptureService')
        with self.assertRaisesRegex(AssertionError, "phone-capture services"):
            verify_release_runtime_manifest(release_with_capture(wrong_name))

    def test_queries_allow_only_termux_rivet_browser_and_shizuku(self):
        verify_apk_runtime_manifest(DEBUG_TREE, ALLOWED_PERMISSIONS)
        verify_release_runtime_manifest(release_with_queries(RELEASE_QUERIES))

    def test_missing_or_duplicate_browser_visibility_is_rejected(self):
        for target in ("com.termux", "com.other.browser"):
            with self.assertRaises(AssertionError):
                verify_apk_runtime_manifest(DEBUG_TREE.replace("com.kaiser.rivet.browser", target), ALLOWED_PERMISSIONS)
            with self.assertRaises(AssertionError):
                verify_release_runtime_manifest(release_with_queries(
                    RELEASE_QUERIES.replace("com.kaiser.rivet.browser", target)))

    def test_shizuku_provider_is_accepted_with_the_upstream_security_attributes(self):
        self.assertIn("moe.shizuku.manager.permission.API_V23", ALLOWED_PERMISSIONS)
        verify_apk_runtime_manifest(DEBUG_TREE + DEBUG_SHIZUKU_PROVIDER, ALLOWED_PERMISSIONS)
        verify_release_runtime_manifest(release_with_provider(RELEASE_SHIZUKU_PROVIDER))

    def test_shizuku_provider_requires_its_permission_export_and_authority(self):
        for old, new in (
            ("0xffffffff", "0x00000000"),
            ('android:permission(0x01010006)="android.permission.INTERACT_ACROSS_USERS_FULL"',
             'android:permission(0x01010006)="android.permission.INTERNET"'),
        ):
            with self.subTest(change=(old, new)):
                with self.assertRaises(AssertionError):
                    verify_apk_runtime_manifest(DEBUG_TREE + DEBUG_SHIZUKU_PROVIDER.replace(old, new),
                        ALLOWED_PERMISSIONS)
        for old, new in (
            ('android:exported="true"', 'android:exported="false"'),
            ('android:multiprocess="false"', 'android:multiprocess="true"'),
            ('android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"',
             'android:permission="android.permission.INTERNET"'),
            ('com.kaiser.rivet.shizuku"', 'com.kaiser.rivet.other"'),
        ):
            with self.subTest(change=(old, new)):
                with self.assertRaises(AssertionError):
                    verify_release_runtime_manifest(
                        release_with_provider(RELEASE_SHIZUKU_PROVIDER.replace(old, new)))

    def test_shizuku_query_is_required_and_no_extra_visibility_is_allowed(self):
        without = DEBUG_QUERIES.replace(
            '    E: package\n      A: android:name(0x01010003)="moe.shizuku.privileged.api" (Raw: "moe.shizuku.privileged.api")\n', '')
        with self.assertRaises(AssertionError):
            verify_apk_runtime_manifest(DEBUG_TREE.replace(DEBUG_QUERIES, without), ALLOWED_PERMISSIONS)
        release_without = RELEASE_QUERIES.replace(
            '        <package android:name="moe.shizuku.privileged.api" />\n', '')
        with self.assertRaises(AssertionError):
            verify_release_runtime_manifest(release_with_queries(release_without))

    def test_bridge_permission_is_required_but_no_other_browser_permission_is_allowed(self):
        bridge = "com.kaiser.rivet.browser.permission.BRIDGE"
        self.assertIn(bridge, ALLOWED_PERMISSIONS)
        with self.assertRaises(AssertionError):
            verify_apk_runtime_manifest(DEBUG_TREE, ALLOWED_PERMISSIONS - {bridge})
        with self.assertRaises(AssertionError):
            verify_release_runtime_manifest(RELEASE_MANIFEST.replace(bridge, bridge + "_DEBUG"))

    def test_queries_reject_undeclared_or_duplicate_packages(self):
        extra = DEBUG_QUERIES + (
            '    E: package\n'
            '      A: android:name(0x01010003)="com.example.other" (Raw: "com.example.other")\n')
        with self.assertRaisesRegex(AssertionError, "Termux, Rivet Browser and Shizuku"):
            verify_apk_runtime_manifest(DEBUG_TREE.replace(DEBUG_QUERIES, extra), ALLOWED_PERMISSIONS)
        wrong = DEBUG_QUERIES.replace('"com.termux"', '"com.example.other"')
        with self.assertRaisesRegex(AssertionError, "Termux, Rivet Browser and Shizuku"):
            verify_apk_runtime_manifest(DEBUG_TREE.replace(DEBUG_QUERIES, wrong), ALLOWED_PERMISSIONS)

        release_extra = RELEASE_QUERIES.replace(
            '<package android:name="com.termux" />',
            '<package android:name="com.termux" />\n        <package android:name="com.example.other" />')
        with self.assertRaisesRegex(AssertionError, "Termux, Rivet Browser and Shizuku"):
            verify_release_runtime_manifest(release_with_queries(release_extra))
        release_wrong = RELEASE_QUERIES.replace('com.termux', 'com.example.other')
        with self.assertRaisesRegex(AssertionError, "Termux, Rivet Browser and Shizuku"):
            verify_release_runtime_manifest(release_with_queries(release_wrong))


class AlarmManifestJiTTest(unittest.TestCase):
    def test_alarm_time_uses_os_special_access_only(self):
        exact = "android.permission.SCHEDULE_EXACT_ALARM"
        self.assertIn(exact, ALLOWED_PERMISSIONS)
        with self.assertRaises(AssertionError):
            verify_apk_runtime_manifest(DEBUG_TREE, ALLOWED_PERMISSIONS - {exact})
        with self.assertRaises(AssertionError):
            verify_release_runtime_manifest(RELEASE_MANIFEST.replace(exact, "android.permission.USE_EXACT_ALARM"))

    def test_the_paired_alarm_components_pass_in_debug(self):
        verify_apk_runtime_manifest(DEBUG_TREE, ALLOWED_PERMISSIONS | {"android.permission.RECEIVE_BOOT_COMPLETED"})

    def test_the_paired_alarm_components_pass_in_release(self):
        verify_release_runtime_manifest(RELEASE_MANIFEST)

    def test_the_receiver_is_private_and_the_job_requires_android(self):
        for original, changed in (
            ("android.permission.BIND_JOB_SERVICE", "android.permission.INTERNET"),
            ("android.permission.BIND_JOB_SERVICE", ""),
            ("TIME_SET", "TIMEZONE_CHANGED"),
            ("SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED", "MANAGE_EXACT_ALARMS"),
            ("MY_PACKAGE_REPLACED", "PACKAGE_REPLACED"),
            ("BOOT_COMPLETED", "LOCKED_BOOT_COMPLETED"),
            ("ModelAlarmReceiver", "OtherReceiver"),
            ("ModelAlarmJob", "OtherService"),
        ):
            with self.subTest(change=(original, changed)):
                with self.assertRaises(AssertionError):
                    verify_apk_runtime_manifest(DEBUG_TREE.replace(original, changed), ALLOWED_PERMISSIONS)
                with self.assertRaises(AssertionError):
                    verify_release_runtime_manifest(RELEASE_MANIFEST.replace(original, changed))
        for ordinary, danger in (("false", "true"), ("true", "false")):
            with self.assertRaises(AssertionError):
                verify_release_runtime_manifest(RELEASE_MANIFEST.replace(
                    'android:exported="' + ordinary + '"', 'android:exported="' + danger + '"', 1))
        for mask, changed in (("0x00000000", "0xffffffff"), ("0xffffffff", "0x0")):
            with self.assertRaises(AssertionError):
                verify_apk_runtime_manifest(DEBUG_TREE.replace(
                    DEBUG_ALARM, DEBUG_ALARM.replace(mask, changed)), ALLOWED_PERMISSIONS)

    def test_alarm_wake_service_has_no_public_or_extra_entry_point(self):
        for old, new in (("AlarmWakeService", "UnexpectedRunner"),
                         ('android:exported="false" android:foregroundServiceType="specialUse"',
                          'android:exported="true" android:foregroundServiceType="specialUse"'),
                         ('android:exported="false" android:foregroundServiceType="specialUse"',
                          'android:exported="false" android:foregroundServiceType="specialUse|dataSync"'),
                         ("Visible execution of an alarm scheduled in a Rivet conversation.", "Other purpose")):
            with self.subTest(change=new), self.assertRaises(AssertionError):
                verify_release_runtime_manifest(RELEASE_MANIFEST.replace(old, new))

    def test_alarm_receiver_is_the_only_boot_target_and_does_not_widen_process_rights(self):
        with self.assertRaises(AssertionError):
            verify_apk_runtime_manifest(DEBUG_TREE + DEBUG_ALARM, ALLOWED_PERMISSIONS)
        with self.assertRaises(AssertionError):
            verify_apk_runtime_manifest(DEBUG_TREE, ALLOWED_PERMISSIONS - {"android.permission.RECEIVE_BOOT_COMPLETED"})
        for addition in (
            '<uses-permission-sdk-23 android:name="android.permission.SCHEDULE_EXACT_ALARM" />',
            '<uses-permission android:name="android.permission.USE_EXACT_ALARM" />',
        ):
            with self.assertRaises(AssertionError):
                verify_release_runtime_manifest(RELEASE_MANIFEST.replace("<application>", addition + "<application>"))
        for replacement in ('android:process=":alarm"', 'android:directBootAware="true"', 'android:enabled="false"'):
            with self.assertRaises(AssertionError):
                verify_release_runtime_manifest(RELEASE_MANIFEST.replace(
                    'android:name=".alarm.ModelAlarmReceiver"', 'android:name=".alarm.ModelAlarmReceiver" ' + replacement))
        with self.assertRaises(AssertionError):
            verify_release_runtime_manifest(RELEASE_MANIFEST.replace(
                '</application>', '<activity><intent-filter><action android:name="android.intent.action.BOOT_COMPLETED" />'
                '</intent-filter></activity></application>'))


if __name__ == "__main__":
    unittest.main()
