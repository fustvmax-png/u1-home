#!/usr/bin/env bash
# Construit et signe MultiACE.apk sans Gradle ni Android Studio.
# Toolchain : JDK 17 + Android platform 35 + build-tools 35.0.0,
# téléchargés dans $TOOLCHAIN_DIR si absents (défaut : ~/.multiace-toolchain,
# car /tmp peut être trop petit ; surchargeable via TOOLCHAIN_DIR).
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TOOLCHAIN_DIR="${TOOLCHAIN_DIR:-$HOME/.multiace-toolchain}"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAIN_DIR/jdk}"
ANDROID_HOME="${ANDROID_HOME:-$TOOLCHAIN_DIR/android-sdk}"
PLATFORM_JAR="$ANDROID_HOME/platforms/android-35/android.jar"
BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0"
OUTPUT_APK="${OUTPUT_APK:-$HOME/workspace/your_files/MultiACE.apk}"
KEYSTORE="$PROJECT_DIR/multiace.keystore"
# Mot de passe du keystore fourni par la variable KEYSTORE_PASS (jamais dans le dépôt).
# Conserver multiace.keystore précieusement : les mises à jour doivent être
# signées avec la même clé pour s'installer par-dessus l'ancienne version.
KEYSTORE_PASS="${KEYSTORE_PASS:?Definir KEYSTORE_PASS dans l environnement}"
KEY_ALIAS="multiace"

bootstrap_toolchain() {
    mkdir -p "$TOOLCHAIN_DIR/dl"
    cd "$TOOLCHAIN_DIR/dl"
    if [ ! -x "$JAVA_HOME/bin/javac" ]; then
        echo "Téléchargement du JDK 17 (Temurin)…"
        curl -L --fail -o jdk17.tar.gz \
            'https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse'
        mkdir -p "$JAVA_HOME"
        tar xzf jdk17.tar.gz -C "$JAVA_HOME" --strip-components=1
    fi
    if [ ! -f "$PLATFORM_JAR" ]; then
        echo "Téléchargement de la plateforme Android 35…"
        curl -L --fail -o platform35.zip \
            'https://dl.google.com/android/repository/platform-35_r02.zip'
        mkdir -p "$ANDROID_HOME/platforms"
        unzip -q -o platform35.zip -d "$ANDROID_HOME/platforms"
    fi
    if [ ! -x "$BUILD_TOOLS/aapt2" ]; then
        echo "Téléchargement des build-tools 35.0.0…"
        curl -L --fail -o buildtools35.zip \
            'https://dl.google.com/android/repository/build-tools_r35_linux.zip'
        rm -rf "$TOOLCHAIN_DIR/bt-extract"
        mkdir -p "$TOOLCHAIN_DIR/bt-extract" "$ANDROID_HOME/build-tools"
        unzip -q -o buildtools35.zip -d "$TOOLCHAIN_DIR/bt-extract"
        rm -rf "$BUILD_TOOLS"
        mv "$TOOLCHAIN_DIR/bt-extract/android-15" "$BUILD_TOOLS"
        rm -rf "$TOOLCHAIN_DIR/bt-extract"
    fi
}

bootstrap_toolchain
export PATH="$JAVA_HOME/bin:$PATH"

if [ ! -f "$KEYSTORE" ]; then
    echo "Génération de la clé de signature…"
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -alias "$KEY_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$KEYSTORE_PASS" -keypass "$KEYSTORE_PASS" \
        -dname "CN=Fabrice MultiACE, OU=Personnel, O=Fabrice, C=FR"
fi

BUILD_DIR="$PROJECT_DIR/build"
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/compiled" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex"
mkdir -p "$(dirname "$OUTPUT_APK")"

# Langue par défaut de l'APK (v10.2) : fr (défaut) ou en.
U1HOME_DEFAULT_LANG="${U1HOME_DEFAULT_LANG:-fr}"
case "$U1HOME_DEFAULT_LANG" in
    fr|en) ;;
    *) echo "U1HOME_DEFAULT_LANG doit valoir fr ou en" >&2; exit 1 ;;
esac
sed "s/__U1HOME_DEFAULT_LANG__/$U1HOME_DEFAULT_LANG/" \
    "$PROJECT_DIR/AndroidManifest.xml" > "$BUILD_DIR/AndroidManifest.xml"
echo "Langue par défaut de l'APK : $U1HOME_DEFAULT_LANG"

echo "Compilation des ressources…"
"$BUILD_TOOLS/aapt2" compile --dir "$PROJECT_DIR/res" -o "$BUILD_DIR/compiled/res.zip"
"$BUILD_TOOLS/aapt2" link \
    -I "$PLATFORM_JAR" \
    --manifest "$BUILD_DIR/AndroidManifest.xml" \
    --java "$BUILD_DIR/gen" \
    --min-sdk-version 26 --target-sdk-version 35 \
    --version-code 54 --version-name 10.2 \
    -A "$PROJECT_DIR/assets" \
    -o "$BUILD_DIR/unsigned.apk" \
    "$BUILD_DIR/compiled/res.zip"

echo "Compilation Java…"
find "$PROJECT_DIR/src" "$BUILD_DIR/gen" -name '*.java' > "$BUILD_DIR/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 \
    -bootclasspath "$PLATFORM_JAR" \
    -classpath "$PLATFORM_JAR" \
    -d "$BUILD_DIR/classes" \
    @"$BUILD_DIR/sources.txt"

echo "Conversion en DEX…"
# shellcheck disable=SC2046
"$BUILD_TOOLS/d8" --release --lib "$PLATFORM_JAR" \
    --output "$BUILD_DIR/dex" \
    $(find "$BUILD_DIR/classes" -name '*.class')

(cd "$BUILD_DIR/dex" && zip -q "$BUILD_DIR/unsigned.apk" classes.dex)
# Moteur Snapmaker Orca embarque (v9.1, arm64 uniquement, AGPL-3.0).
# Bibliotheque compressee dans l'APK, extraite a l'installation
# (extractNativeLibs=true) : APK beaucoup plus leger qu'en stocke.
# IMPORTANT (correctif 9.1) : ne jamais reecrire tout l'APK en
# ZIP_DEFLATED. resources.arsc doit rester STOCKE (non compresse)
# et aligne, sinon Android refuse l'installation
# (INSTALL_PARSE_FAILED_RESOURCES_ARSC_COMPRESSED, "Application
# non installee"). On ajoute donc le .so directement au chemin
# lib/arm64-v8a/ attendu, sans toucher aux autres entrees.
mkdir -p "$BUILD_DIR/native/lib/arm64-v8a"
cp "$PROJECT_DIR/jniLibs/arm64-v8a/libprusaslicer-jni.so" \
    "$BUILD_DIR/native/lib/arm64-v8a/"
(cd "$BUILD_DIR/native" && zip -q -9 "$BUILD_DIR/unsigned.apk" \
    lib/arm64-v8a/libprusaslicer-jni.so)

echo "Alignement et signature…"
"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"
"$BUILD_TOOLS/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KEYSTORE_PASS" \
    --key-pass "pass:$KEYSTORE_PASS" \
    --out "$OUTPUT_APK" \
    "$BUILD_DIR/aligned.apk"

echo "Vérification…"
"$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$OUTPUT_APK"
"$BUILD_TOOLS/aapt2" dump badging "$OUTPUT_APK" | awk 'NR<=8'
echo "Manifeste compilé (widget caméra) :"
"$BUILD_TOOLS/aapt2" dump xmltree "$OUTPUT_APK" --file AndroidManifest.xml \
    | grep -E "CameraWidgetProvider|PrintWidgetProvider|PrintMonitorService|android.appwidget.provider|widget_info|BOOT_COMPLETED|POST_NOTIFICATIONS|FOREGROUND_SERVICE|SCHEDULE_EXACT_ALARM|REQUEST_IGNORE_BATTERY_OPTIMIZATIONS|com.tailscale.ipn" || true
unzip -l "$OUTPUT_APK"
sha256sum "$OUTPUT_APK"
ls -lh "$OUTPUT_APK"
echo "APK prêt : $OUTPUT_APK"
