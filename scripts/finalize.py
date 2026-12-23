"""Release audit: run after the Gradle tests/builds/lint in README. Version comes from app/build.gradle.kts."""
from pathlib import Path
import subprocess,os,re,json,hashlib,shutil,zipfile,struct,xml.etree.ElementTree as ET
root=Path(__file__).resolve().parents[1];art=root/'artifacts';art.mkdir(exist_ok=True)
android='{http://schemas.android.com/apk/res/android}'
# The installed JDK 17 (Eclipse Adoptium updates itself: 17.0.20 -> 17.0.21 on 2026-11-08).
env=dict(os.environ,JAVA_HOME=str(max(Path('C:/Program Files/Eclipse Adoptium').glob('jdk-17*'))))
sdk=Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or Path.home()/'AppData/Local/Android/Sdk')
tools=sdk/'build-tools/36.0.0'
permissions={'android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS','android.permission.FOREGROUND_SERVICE','android.permission.WRITE_SECURE_SETTINGS','android.permission.ACCESS_NETWORK_STATE','android.permission.INTERNET','android.permission.ACCESS_LOCAL_NETWORK','android.permission.POST_NOTIFICATIONS','android.permission.RECEIVE_BOOT_COMPLETED','android.permission.USE_FULL_SCREEN_INTENT','app.bluedotoff.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION','moe.shizuku.manager.permission.API_V23'}
gradle=(root/'app/build.gradle.kts').read_text(encoding='utf-8-sig')
# The owner's test-only watch log file (2026-11-09) must never reach a published release.
assert '"TEST_LOG", "false"' in gradle,'TEST_LOG is on: test builds only, set it to "false" before a release'
result={'version':re.search(r'versionName = "([^"]+)"',gradle)[1],'versionCode':int(re.search(r'versionCode = (\d+)',gradle)[1]),'compileSdk':37,'targetSdk':37,'apks':{},'testCounts':{},'lint':{}}
for variant,suffix,expected in [('localDebug','','3b3b208f92d3d437acf30c333d9a7b5b0bc8f535056e18edd82df2701db2be0c'),('localRelease','-release','619fe1ecbdf59d5d0b838ddc6420e58be90f828be11cb61fe6c8e6aa4ceaad62')]:
    kind='debug' if variant=='localDebug' else 'release'
    apk=root/f'app/build/outputs/apk/local/{kind}/app-local-{kind}.apk'
    manifest=ET.parse(root/f'app/build/intermediates/merged_manifests/{variant}/process{variant[0].upper()+variant[1:]}Manifest/AndroidManifest.xml').getroot()
    assert manifest.attrib[android+'versionName']==result['version']
    assert int(manifest.attrib[android+'versionCode'])==result['versionCode']
    assert {e.attrib[android+'name'] for e in manifest.findall('uses-permission')}==permissions
    application=manifest.find('application');assert application.attrib[android+'allowBackup']=='false'
    # The installed app and its launcher must carry the official name, in both variants.
    assert manifest.attrib['package']=='app.bluedotoff'
    label=application.attrib[android+'label']
    assert label=='bluedotOFF',f'Unexpected app label in {kind}'
    launchers=[e for e in application if e.tag in ('activity','activity-alias')
        and any(c.get(android+'name')=='android.intent.category.LAUNCHER' for c in e.iter('category'))]
    # Both legacy shortcuts must keep the permanent icon. Holiday artwork is in-app only.
    expected_aliases={'app.bluedotoff.RegularLauncher':('true','@mipmap/ic_launcher'), 'app.bluedotoff.ChristmasLauncher':('false','@mipmap/ic_launcher')}
    assert len(launchers)==2 and {e.get(android+'name') for e in launchers}==set(expected_aliases)
    for e in launchers:
        assert e.tag=='activity-alias' and e.get(android+'targetActivity')=='app.bluedotoff.MainActivity'
        assert e.get(android+'label',label)==label and e.get(android+'exported')=='true'
        assert (e.get(android+'enabled'),e.get(android+'icon'))==expected_aliases[e.get(android+'name')]
    assert next(e for e in application.findall('receiver') if e.get(android+'name')=='app.bluedotoff.HolidayIconReceiver').get(android+'exported')=='false'
    badging=subprocess.run([str(tools/'aapt2.exe'),'dump','badging',str(apk)],capture_output=True,check=True).stdout.decode('utf-8')
    assert "application-label:'bluedotOFF'" in badging.splitlines()
    assert all(line.endswith(":'bluedotOFF'") for line in badging.splitlines() if line.startswith("application-label-"))
    result['appLabel']=label
    services={s.attrib[android+'name']:s for s in application.findall('service')}
    assert set(services)=={'app.bluedotoff.adb.PairingLifetimeService','app.bluedotoff.adb.WirelessReleaseJob','app.bluedotoff.UpdateCheckJob','app.bluedotoff.RestartRecoveryJob','app.bluedotoff.WatchRecoveryJob','app.bluedotoff.WatchSafetyNetJob','app.bluedotoff.WidgetCheckService'}
    # Widget refresh without the watch: not exported (only the app's own widget tap starts it), short foreground service.
    check=services['app.bluedotoff.WidgetCheckService'];assert check.attrib[android+'exported']=='false' and check.attrib[android+'foregroundServiceType']=='shortService' and not check.findall('intent-filter')
    pairing=services['app.bluedotoff.adb.PairingLifetimeService']
    assert pairing.attrib[android+'exported']=='false' and pairing.attrib[android+'foregroundServiceType']=='shortService' and pairing.attrib[android+'stopWithTask']=='true'
    for name in ['app.bluedotoff.adb.WirelessReleaseJob','app.bluedotoff.UpdateCheckJob','app.bluedotoff.RestartRecoveryJob','app.bluedotoff.WatchRecoveryJob','app.bluedotoff.WatchSafetyNetJob']:
        assert services[name].attrib[android+'exported']=='false' and services[name].attrib[android+'permission']=='android.permission.BIND_JOB_SERVICE'
    # 1.3.6 (issue #10): Shizuku appears only as its API permission, its binder provider (+ its V3 marker) and the package query.
    assert sorted(e.tag+':'+e.attrib.get(android+'name','') for e in manifest.iter() if 'shizuku' in str(e.attrib).lower())==['meta-data:moe.shizuku.client.V3_SUPPORT','package:moe.shizuku.privileged.api','provider:rikka.shizuku.ShizukuProvider','uses-permission:moe.shizuku.manager.permission.API_V23']
    assert next(e for e in application.findall('activity') if e.attrib[android+'name'].endswith('LocalAdbSetupActivity')).attrib[android+'exported']=='false'
    assert next(e for e in application.findall('receiver') if e.attrib[android+'name'].endswith('PairingReplyReceiver')).attrib[android+'exported']=='false'
    assert next(e for e in application.findall('receiver') if e.attrib[android+'name'].endswith('LifecycleReceiver')).attrib[android+'exported']=='false'
    # 1.3.0 widget: exported for the launcher, but it only redraws from stored state on these broadcasts.
    widget=next(e for e in application.findall('receiver') if e.attrib[android+'name'].endswith('StatusWidgetReceiver'))
    assert {a.attrib[android+'name'] for f in widget.findall('intent-filter') for a in f.findall('action')}=={'android.appwidget.action.APPWIDGET_UPDATE','android.intent.action.TIMEZONE_CHANGED','android.intent.action.TIME_SET','android.intent.action.LOCALE_CHANGED'}
    # The widget's refresh icon starts a watch check: only its own PendingIntent may reach it.
    refresh=next(e for e in application.findall('receiver') if e.attrib[android+'name'].endswith('WidgetRefreshReceiver'))
    assert refresh.attrib[android+'exported']=='false' and not refresh.findall('intent-filter')
    providers={p.attrib[android+'name']:p for p in application.findall('provider')}
    assert set(providers)=={'app.bluedotoff.adb.WatchBridgeProvider','androidx.startup.InitializationProvider','rikka.shizuku.ShizukuProvider'}
    shizuku=providers['rikka.shizuku.ShizukuProvider']
    assert shizuku.attrib[android+'authorities']=='app.bluedotoff.shizuku' and shizuku.attrib[android+'permission']=='android.permission.INTERACT_ACROSS_USERS_FULL' and shizuku.attrib[android+'multiprocess']=='false'
    watch=providers['app.bluedotoff.adb.WatchBridgeProvider']
    assert watch.attrib[android+'authorities']=='app.bluedotoff.watch' and watch.attrib[android+'permission']=='android.permission.INTERACT_ACROSS_USERS_FULL'
    assert providers['androidx.startup.InitializationProvider'].attrib[android+'exported']=='false'
    sign=subprocess.run([str(tools/'apksigner.bat'),'verify','--print-certs',str(apk)],capture_output=True,text=True,env=env);assert sign.returncode==0
    cert=next(line.split(': ',1)[1].strip() for line in sign.stdout.splitlines() if 'certificate SHA-256 digest:' in line);assert cert==expected
    align=subprocess.run([str(tools/'zipalign.exe'),'-c','-P','16','4',str(apk)],capture_output=True);assert align.returncode==0
    with zipfile.ZipFile(apk) as z:
        # The Shizuku API is the only new library (1.3.6), shipped with its MIT license.
        assert 'assets/licenses/Shizuku-API-LICENSE.txt' in z.namelist()
        native=z.read('lib/arm64-v8a/libbluedot_adb.so');assert native[:5]==b'\x7fELF\x02'
        phoff=struct.unpack_from('<Q',native,32)[0];size,count=struct.unpack_from('<HH',native,54)
        loads=[struct.unpack_from('<IIQQQQQQ',native,phoff+i*size)[7] for i in range(count) if struct.unpack_from('<I',native,phoff+i*size)[0]==1]
        assert loads and all(a>=16384 for a in loads)
        assert not re.search(rb'[A-Za-z]:[\\/]Users[\\/]',native)  # no build-machine paths (-ffile-prefix-map)
        licenses=[name for name in z.namelist() if name.startswith('assets/') and ('LICENSE' in name or 'NOTICE' in name)];assert len(licenses)>=3
    body=(root/f'app/build/reports/lint-results-{variant}.txt').read_text(encoding='utf-8-sig');match=re.search(r'(\d+) errors, (\d+) warnings',body);assert match and int(match[1])==0
    result['lint'][kind]={'errors':0,'warnings':int(match[2])}
    output=art/f'bluedotOFF-{result["version"]}{suffix}.apk';shutil.copy2(apk,output)
    result['apks'][kind]={'file':output.name,'sha256':hashlib.sha256(output.read_bytes()).hexdigest(),'bytes':output.stat().st_size,'signerSha256':cert,'nativeLoadAlignment':loads,'zipAlignmentPass':True,'licenseAssets':licenses}
for directory in ['core/build/test-results/test','app/build/test-results/testLocalDebugUnitTest','app/build/test-results/testLocalReleaseUnitTest']:
    suites=[ET.parse(p).getroot() for p in (root/directory).glob('TEST-*.xml')];assert suites and all(int(s.get(k,0))==0 for s in suites for k in ['errors','failures','skipped'])
    result['testCounts'][directory]=sum(int(s.get('tests',0)) for s in suites)
source=list((root/'app/src/main/java').rglob('*.kt'))+list((root/'app/src/local/java').rglob('*.kt'))+list((root/'core/src/main').rglob('*.kt'))
for p in source:
    if p.name in {"MinimalPrivilegedHelper.kt","WirelessControls.kt","ShizukuStart.kt"}:continue
    text=p.read_text(encoding='utf-8-sig');assert not re.search(r'Runtime\.getRuntime|ProcessBuilder|bindUserService\(|grantRuntimePermission\(|revokeRuntimePermission\(|setSystemProperty\(|Settings\.(?:Global|Secure|System)\.put|setLocationEnabled\(|import (?:rikka|moe)\.shizuku',text),p
opens=[p.name for p in source for _ in re.finditer(r'openConnection\(|Socket\(|HttpClient|OkHttp|WebView',p.read_text(encoding='utf-8-sig'))]
assert sorted(opens)==['UpdateCheck.kt','WatchOwnerLock.kt'],opens
# Special build: exactly one abstract local socket for exclusion; no accepted connection or payload channel.
owner_lock=(root/'app/src/main/java/app/bluedotoff/adb/WatchOwnerLock.kt').read_text(encoding='utf-8')
assert owner_lock.count('LocalServerSocket(')==1 and 'LocalServerSocket("app.bluedotoff.watch.owner.u0")' in owner_lock
assert 'OsConstants.FD_CLOEXEC' in owner_lock and 'OsConstants.F_SETFD' in owner_lock
assert not re.search(r'\.accept\(|getInputStream\(|getOutputStream\(|\.connect\(|java\.net\.|android\.net\.LocalSocket\(',owner_lock)
update=(root/'app/src/main/java/app/bluedotoff/UpdateCheck.kt').read_text(encoding='utf-8')
assert 'const val API="https://api.github.com/repos/mattewbel/bluedotOFF/releases/latest"' in update and update.count('openConnection(')==1 and 'java.net.URL(API)' in update
native=(root/'app/src/main/cpp/native_adb.cpp').read_text();assert 'addr.sin_addr.s_addr=htonl(INADDR_LOOPBACK)' in native and native.count('int r=connect(')==1
helper=(root/'app/src/main/java/app/bluedotoff/adb/MinimalPrivilegedHelper.kt').read_text()
assert helper.count('parcelRead("permissionmgr","updatePermissionFlags"')==1
assert 'it.writeString("android.permission.ACCESS_FINE_LOCATION");it.writeInt(256);it.writeInt(wanted);it.writeInt(1);it.writeString("default:0");it.writeInt(0)' in helper
controls=(root/'app/src/main/java/app/bluedotoff/adb/WirelessControls.kt').read_text(encoding='utf-8')
assert controls.count('Settings.Global.putInt(')==3
assert 'Settings.Global.putInt(context.contentResolver,"adb_wifi_enabled",1)' in controls
assert 'Settings.Global.putInt(context.contentResolver,"adb_wifi_enabled",0)' in controls
# Before uninstalling: the additional write is OFF only, for these two fixed debugging keys, with permission.
debug_off=controls.split('fun disableDebugging(){',1)[1].split('// Diagnostics only:',1)[0]
assert 'if(!granted)return' in debug_off
assert 'for(key in listOf("adb_wifi_enabled",Settings.Global.ADB_ENABLED))' in debug_off
assert 'Settings.Global.putInt(context.contentResolver,key,0)' in debug_off
# 1.3.0: the pairing expiry (owner 2026-10-29): off, and back to the value it had before.
assert controls.count('Settings.Global.putString(')==2 and 'const val TIMEOUT="adb_allowed_connection_time"' in controls
assert 'Settings.Global.putString(context.contentResolver,TIMEOUT,"0")' in controls
assert 'Settings.Global.putString(context.contentResolver,TIMEOUT,before.ifEmpty{null})' in controls
assert all(f'Settings.{kind}.put' not in controls for kind in ['Secure','System'])
assert helper.count('ProcessBuilder(')==2
for operation in ['grant','revoke']:
    assert 'ProcessBuilder("/system/bin/pm","'+operation+'","--user","0","app.bluedotoff","android.permission.WRITE_SECURE_SETTINGS")' in helper
assert not re.search(r'Settings\.(?:Global|Secure|System)\.put',helper)
assert not re.search(r'ProcessBuilder|Runtime\.getRuntime|updatePermissionFlags',controls)
# 1.3.6 Shizuku: one UserService bind, and its shell process runs only the fixed "PC로 시작" script (no other command).
shizuku=(root/'app/src/main/java/app/bluedotoff/adb/ShizukuStart.kt').read_text(encoding='utf-8-sig')
assert shizuku.count('Shizuku.bindUserService(')==1 and shizuku.count('ProcessBuilder(')==1 and 'ProcessBuilder("sh","-c",PcStart.SCRIPT)' in shizuku and 'check(android.os.Process.myUid()==2000)' in shizuku
assert not re.search(r'Runtime\.getRuntime|newProcess|grantRuntimePermission\(|Settings\.(?:Global|Secure|System)\.put|updatePermissionFlags',shizuku)
assert [p.name for p in source if re.search(r'import (?:rikka|moe)\.shizuku|rikka\.shizuku\.',p.read_text(encoding='utf-8-sig'))]==['ShizukuStart.kt']
# Provenance: which source the audited APKs came from, and whether it had uncommitted changes.
git=lambda *a:subprocess.run(['git',*a],cwd=root,capture_output=True,text=True,check=True).stdout.strip()
result['source']={'commit':git('rev-parse','HEAD'),'uncommittedChanges':bool(git('status','--porcelain','--','.'))}
result['mergedPermissions']=sorted(permissions);result['staticAudit']='fixed-loopback ADB + one opt-in GitHub release check + one non-accepting abstract owner lock, typed allowlist, single narrow FINE setter; pattern/manifest/dex checks, not a formal proof'
(art/f"build-audit-{result['version']}.json").write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf-8')
# Published next to the release APK so anyone (or any analysis tool) can confirm a file is the official build.
rel=result['apks']['release'];sig=':'.join(rel['signerSha256'][i:i+2] for i in range(0,64,2)).upper()
(art/f"bluedotOFF-{result['version']}-checksums.txt").write_text(''.join(line+'\n' for line in [rel['file'],'SHA-256: '+rel['sha256'],'Signing certificate SHA-256: '+sig]),encoding='utf-8')
if result['source']['uncommittedChanges']:print('WARNING: built from uncommitted changes; commit before publishing.')
print(json.dumps(result,ensure_ascii=False,indent=2))
