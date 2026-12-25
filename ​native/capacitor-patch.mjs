import fs from 'fs';
import path from 'path';

const PKG = 'com.bionotes.shortnotes';
const PKG_PATH = PKG.replace(/\./g, '/');
const javaDest = path.join('android', 'app', 'src', 'main', 'java', PKG_PATH);
fs.mkdirSync(javaDest, { recursive: true });

for (const name of [
  'MainActivity.java',
  'DoriNativePlugin.java',
  'DoriMessagingService.java',
  'DoriCallService.java',
  'DoriScreenShareService.java'
]) {
  fs.copyFileSync(path.join('native', name), path.join(javaDest, name));
}

// 1. App name -> "Dori"
const stringsPath = 'android/app/src/main/res/values/strings.xml';
if (fs.existsSync(stringsPath)) {
  let s = fs.readFileSync(stringsPath, 'utf8');
  s = s.replace(/<string name="app_name">.*?<\/string>/, '<string name="app_name">Dori</string>');
  s = s.replace(/<string name="title_activity_main">.*?<\/string>/, '<string name="title_activity_main">Dori</string>');
  fs.writeFileSync(stringsPath, s);
}

// 2. Neutral sage-green notebook adaptive icon
const drawableDir = 'android/app/src/main/res/drawable';
const mipmapAnyDir = 'android/app/src/main/res/mipmap-anydpi-v26';
fs.mkdirSync(drawableDir, { recursive: true });
fs.mkdirSync(mipmapAnyDir, { recursive: true });

fs.writeFileSync(path.join(drawableDir, 'ic_bio_bg.xml'), `<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <path android:fillColor="#059669" android:pathData="M0,0h108v108h-108z"/>
</vector>`);

fs.writeFileSync(path.join(drawableDir, 'ic_bio_fg.xml'), `<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <path android:fillColor="#FFFFFF" android:pathData="M34,26h36c3.3,0 6,2.7 6,6v44c0,3.3 -2.7,6 -6,6H34c-3.3,0 -6,-2.7 -6,-6V32c0,-3.3 2.7,-6 6,-6z"/>
    <path android:fillColor="#059669" android:pathData="M38,40h30v4h-30zM38,52h30v4h-30zM38,64h20v4h-20z"/>
</vector>`);

const adaptiveXml = `<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_bio_bg"/>
    <foreground android:drawable="@drawable/ic_bio_fg"/>
</adaptive-icon>`;
fs.writeFileSync(path.join(mipmapAnyDir, 'ic_launcher.xml'), adaptiveXml);
fs.writeFileSync(path.join(mipmapAnyDir, 'ic_launcher_round.xml'), adaptiveXml);

// 3. Patch AndroidManifest.xml with all permissions + services
const manifestPath = 'android/app/src/main/AndroidManifest.xml';
let manifest = fs.readFileSync(manifestPath, 'utf8');

const permissions = [
  '<uses-permission android:name="android.permission.INTERNET" />',
  '<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />',
  '<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />',
  '<uses-permission android:name="android.permission.RECORD_AUDIO" />',
  '<uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />',
  '<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />',
  '<uses-permission android:name="android.permission.CAMERA" />',
  '<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />',
  '<uses-permission android:name="android.permission.VIBRATE" />',
  '<uses-permission android:name="android.permission.WAKE_LOCK" />',
  '<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />',
  '<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />',
  '<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CAMERA" />',
  '<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />',
  '<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="28" />'
];

const missingPerms = permissions.filter((p) => {
  const m = p.match(/android:name="([^"]+)"/);
  return m && !manifest.includes(m[1]);
});
if (missingPerms.length) {
  manifest = manifest.replace('<application', `${missingPerms.join('\n    ')}\n\n    <application`);
}

if (manifest.includes('android:usesCleartextTraffic=')) {
  manifest = manifest.replace(/android:usesCleartextTraffic="(true|false)"/, 'android:usesCleartextTraffic="false"');
} else {
  manifest = manifest.replace('<application', '<application android:usesCleartextTraffic="false"');
}

const servicesBlock = `
        <service
            android:name=".DoriMessagingService"
            android:exported="false">
            <intent-filter>
                <action android:name="com.google.firebase.MESSAGING_EVENT" />
            </intent-filter>
        </service>
        <service
            android:name=".DoriCallService"
            android:exported="false"
            android:foregroundServiceType="microphone" />
        <service
            android:name=".DoriScreenShareService"
            android:exported="false"
            android:foregroundServiceType="mediaProjection" />
    </application>`;

if (!manifest.includes('DoriMessagingService')) {
  manifest = manifest.replace('</application>', servicesBlock);
}
fs.writeFileSync(manifestPath, manifest);

// 4. Patch root android/build.gradle
const rootGradlePath = 'android/build.gradle';
let rootGradle = fs.readFileSync(rootGradlePath, 'utf8');
if (!rootGradle.includes('com.google.gms:google-services')) {
  rootGradle = rootGradle.replace(
    /dependencies\s*\{/,
    "dependencies {\n        classpath 'com.google.gms:google-services:4.4.2'"
  );
  fs.writeFileSync(rootGradlePath, rootGradle);
}

// 5. Patch android/app/build.gradle
const appGradlePath = 'android/app/build.gradle';
let appGradle = fs.readFileSync(appGradlePath, 'utf8');

if (!appGradle.includes('firebase-messaging')) {
  appGradle = appGradle.replace(
    /dependencies\s*\{/,
    `dependencies {\n    implementation 'com.google.firebase:firebase-messaging:24.0.3'\n    implementation 'androidx.core:core:1.13.1'`
  );
}

if (process.env.HAS_KEYSTORE === '1' && !appGradle.includes('release.keystore')) {
  if (/signingConfigs\s*\{/.test(appGradle)) {
    appGradle = appGradle.replace(
      /signingConfigs\s*\{/,
      `signingConfigs {
        release {
            storeFile file("release.keystore")
            storePassword System.getenv("KEYSTORE_PASSWORD")
            keyAlias System.getenv("KEY_ALIAS")
            keyPassword System.getenv("KEY_PASSWORD")
        }`
    );
  } else {
    const signingBlock = `
    signingConfigs {
        release {
            storeFile file("release.keystore")
            storePassword System.getenv("KEYSTORE_PASSWORD")
            keyAlias System.getenv("KEY_ALIAS")
            keyPassword System.getenv("KEY_PASSWORD")
        }
    }
`;
    appGradle = appGradle.replace(/buildTypes\s*\{/, `${signingBlock}\n    buildTypes {`);
  }

  appGradle = appGradle.replace(
    /(buildTypes\s*\{[\s\S]*?release\s*\{)/,
    '$1\n            signingConfig signingConfigs.release'
  );
}

const hasGoogleServices = fs.existsSync('android/app/google-services.json');
if (hasGoogleServices && !appGradle.includes('com.google.gms.google-services')) {
  appGradle += "\napply plugin: 'com.google.gms.google-services'\n";
}

fs.writeFileSync(appGradlePath, appGradle);
console.log('Native Capacitor patch complete. google-services.json:', hasGoogleServices);
