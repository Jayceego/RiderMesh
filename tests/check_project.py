"""Reference wire-format and static configuration checks (not a native compile)."""
import hashlib
import json
import plistlib
import struct
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SERVICE = 'com.ridermesh.connectivitylab'

def decode(data):
    if len(data) != 80 or data[:4] != b'RML1' or data[4] not in (1, 2):
        return None
    if data[5:8] != bytes(3) or data[20:] != bytes(60):
        return None
    kind, run, seq = struct.unpack('>B3xQI', data[4:20])
    return (kind, run, seq) if seq else None

class ProjectChecks(unittest.TestCase):
    def test_reference_vectors(self):
        for case in json.loads((ROOT/'shared/test-vectors.json').read_text()):
            expected = bytes.fromhex(case['wire_hex'])
            fields = case['kind'], int(case['run_id_hex'], 16), case['sequence']
            with self.subTest(case=case['name']):
                self.assertEqual(struct.pack('>4sB3xQI', b'RML1', *fields) + bytes(60), expected)
                self.assertEqual(decode(expected), fields)
                self.assertIsNone(decode(expected[:-1]))
                for i in [0, 4, 5, 79]:
                    bad = bytearray(expected); bad[i] = 255
                    self.assertIsNone(decode(bad))
    def test_zero_sequence_rejected(self):
        self.assertIsNone(decode(struct.pack('>4sB3xQI', b'RML1', 1, 42, 0) + bytes(60)))
    def test_matching_service_id(self):
        for path in [ROOT/'android/app/src/main/java/com/ridermesh/lab/transport/NearbyLabTransport.kt',
                     ROOT/'ios/RiderMesh/Transport/NearbyLabTransport.swift']:
            self.assertIn('"' + SERVICE + '"', path.read_text())
    def test_ios_permissions_and_service(self):
        p = plistlib.loads((ROOT/'ios/RiderMesh/Info.plist').read_bytes())
        expected = '_' + hashlib.sha256(SERVICE.encode()).hexdigest()[:12].upper() + '._tcp'
        self.assertEqual(p['NSBonjourServices'], [expected])
        self.assertIn('NSLocalNetworkUsageDescription',p)
        self.assertIn('NSBluetoothAlwaysUsageDescription',p)
        self.assertNotIn('UIBackgroundModes',p)
        e = plistlib.loads((ROOT/'ios/RiderMesh/Hotspot.entitlements').read_bytes())
        self.assertTrue(e['com.apple.developer.networking.HotspotConfiguration'])
    def test_android_manifest(self):
        tree = ET.parse(ROOT/'android/app/src/main/AndroidManifest.xml')
        name = '{http://schemas.android.com/apk/res/android}name'
        permissions = {x.get(name) for x in tree.findall('uses-permission')}
        for permission in ('INTERNET','BLUETOOTH_CONNECT','BLUETOOTH_SCAN','BLUETOOTH_ADVERTISE','NEARBY_WIFI_DEVICES'):
            self.assertIn('android.permission.'+permission, permissions)
        for permission in ('RECORD_AUDIO', 'MODIFY_AUDIO_SETTINGS', 'FOREGROUND_SERVICE_MICROPHONE', 'FOREGROUND_SERVICE_CONNECTED_DEVICE'):
            self.assertIn('android.permission.' + permission, permissions)
        service = tree.find('./application/service')
        self.assertEqual(set(service.get('{http://schemas.android.com/apk/res/android}foregroundServiceType').split('|')), {'connectedDevice', 'microphone'})
    def test_voice_protocol_reference(self):
        def decode_voice(data):
            if not 17 <= len(data) <= 1291 or data[:4] != b'RMA1':
                return None
            stream, seq = struct.unpack('>Qi', data[4:16])
            payload = data[16:]
            if not stream or seq <= 0:
                return None
            toc = payload[0]
            if toc & 4:
                return None
            conf, code = toc >> 3, toc & 3
            units = ([4,8,16,24][conf & 3] if conf < 12 else
                     (4 if conf & 1 == 0 else 8) if conf < 16 else 1 << (conf & 3))
            count = 1 if code == 0 else (2 if code < 3 else payload[1] & 63) if len(payload) >= 2 else 0
            return (stream, seq, payload) if 1 <= count <= 48 and units*count == 8 else None
        data = bytes.fromhex('524d41310000000000000007000000010811')
        self.assertEqual(decode_voice(data), (7, 1, bytes.fromhex('0811')))
        self.assertIsNone(decode_voice(data[:15]))
        self.assertIsNone(decode_voice(data[:16]+bytes.fromhex('0c11')))
        self.assertIsNone(decode_voice(data[:16]+bytes.fromhex('0011')))
        self.assertIsNone(decode_voice(data[:12]+bytes(4)+data[16:]))
        self.assertIsNone(decode_voice(data+bytes(1292)))
        self.assertEqual(decode_voice(data[:16]+bytes.fromhex('910102'))[:2], (7,1))
        native = ROOT/'android/app/src/test/java/com/ridermesh/lab/VoiceTest.kt'
        self.assertIn(data.hex(), native.read_text())

    def test_native_opus_build_wiring(self):
        app = ROOT/'android/app'
        cmake = (app/'src/main/cpp/CMakeLists.txt').read_text()
        bridge = (app/'src/main/cpp/ridermesh_opus.c').read_text()
        gradle = (app/'build.gradle.kts').read_text()
        audio = app/'src/main/java/com/ridermesh/lab/audio'
        java = (audio/'NativeOpusBridge.java').read_text()
        session = (audio/'VoiceSession.kt').read_text()
        self.assertIn('opus-1.6.1.tar.gz', cmake)
        self.assertIn('SHA256=6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1', cmake)
        self.assertIn('target_link_libraries(ridermesh_opus PRIVATE opus)', cmake)
        self.assertIn('externalNativeBuild', gradle)
        self.assertIn('versionName = "0.0.7"', gradle)
        self.assertIn('System.loadLibrary("ridermesh_opus")', java)
        for name in ('version','createEncoder','createDecoder','setBitrate','encode','decode','resetDecoder','destroyEncoder','destroyDecoder'):
            self.assertIn('NativeOpusBridge_'+name, bridge)
        self.assertIn('NativeOpus.selfTest()', session)
        self.assertNotIn('PlatformOpus.', session)
        self.assertIn('opus_decode(dec_ptr(handle), packet == NULL ? NULL : encoded', bridge)
        self.assertIn('overflowCannotStrandPlayoutBehindFullBuffer', (app/'src/test/java/com/ridermesh/lab/VoiceTest.kt').read_text())

    def test_helmet_route_and_loss_recovery(self):
        app = ROOT/'android/app/src/main'
        audio = app/'java/com/ridermesh/lab/audio'
        route = (audio/'HelmetRoute.kt').read_text()
        voice = (audio/'VoiceSession.kt').read_text()
        for check in ('TYPE_BLUETOOTH_SCO','TYPE_BLE_HEADSET','input.routedDevice',
                      'output.routedDevice','setCommunicationDevice','removeOnCommunicationDeviceChangedListener'):
            self.assertIn(check,route)
        self.assertLess(voice.index('headset.confirm('),voice.index('capture.start()'))
        self.assertIn('headset?.release()',voice)
        self.assertIn('decode(following.opus, true)',voice)
        self.assertIn('boolean fec', (audio/'NativeOpusBridge.java').read_text())
        c = (app/'cpp/ridermesh_opus.c').read_text()
        for check in ('OPUS_SET_INBAND_FEC(1)','OPUS_SET_PACKET_LOSS_PERC(10)','jboolean fec'):
            self.assertIn(check,c)

    def test_playout_controller(self):
        import subprocess, sys
        subprocess.run([sys.executable,str(ROOT/'tests/check_playout.py')],check=True)

    def test_link_relay_controller(self):
        import subprocess, sys
        subprocess.run([sys.executable,str(ROOT/"tests/check_link_relay.py")],check=True)

    def test_native_tests_share_golden_vector_prefix(self):
        prefix = '524d4c3101000000fedcba987654321001020304'
        self.assertIn(prefix, (ROOT/'android/app/src/test/java/com/ridermesh/lab/ProbeTest.kt').read_text())
        self.assertIn(prefix, (ROOT/'ios/RiderMeshTests/ProbeTests.swift').read_text())

if __name__ == '__main__':
    unittest.main(verbosity=2)
