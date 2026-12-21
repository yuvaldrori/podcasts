.PHONY: all init build build-release test test-ui lint clean verify ci-verify emulator stop-emulator run help describe layout screenshot check-updates benchmark-run

ifeq ($(strip $(ANDROID_HOME)),)
override ANDROID_HOME := $(HOME)/Android/Sdk
endif
export ANDROID_HOME
ADB := $(ANDROID_HOME)/platform-tools/adb
AVDMANAGER := $(ANDROID_HOME)/cmdline-tools/latest/bin/avdmanager

# Default target
all: verify

help:
	@echo "Available commands using Android CLI:"
	@echo "  make init	    - Initialize environment and install required SDKs"
	@echo "  make build	    - Assemble debug APK"
	@echo "  make build-release - Assemble release APK"
	@echo "  make test	    - Run unit tests"
	@echo "  make test-ui       - Run instrumented UI tests on connected device"
	@echo "  make lint	    - Run Android Lint (strict mode)"
	@echo "  make clean	    - Clean build artifacts"
	@echo "  make verify	    - Run clean, lint, test, and debug build"
	@echo "  make ci-verify     - Run lint and unit tests in a single Gradle invocation (CI)"
	@echo "  make check-updates - Check for library and component updates"
	@echo "  make emulator      - Start the Android emulator"
	@echo "  make stop-emulator - Stop the running emulator"
	@echo "  make run	    - Build, install and launch the app"
	@echo "  make describe      - Show project structure and build targets"
	@echo "  make layout        - Inspect the UI layout of the running app"
	@echo "  make screenshot    - Capture a screenshot of the device"
	@echo "  make benchmark-run - Run macrobenchmark tests on the connected device"

# The app compiles against API 37.2 (with minSdk/targetSdk = 37), so provision the API 37.2
# platform, build tools, command-line tools, and emulator system image.
init:
	@echo "Initializing Android environment..."
	chmod +x gradlew
	android init
	android sdk install platforms/android-37.2 build-tools/37.0.0 cmdline-tools/latest emulator platform-tools system-images/android-37.0/google_apis_ps16k/x86_64
	@if [ ! -f local.properties ]; then \
		printf 'sdk.dir=%s\n' "$(ANDROID_HOME)" > local.properties; \
		echo "Created local.properties pointing to $(ANDROID_HOME)"; \
	fi

build:
	./gradlew :app:assembleDebug

build-release:
	./gradlew :app:assembleRelease

test:
	./gradlew :app:testDebugUnitTest

test-ui:
	./gradlew :app:connectedDebugAndroidTest

lint:
	./gradlew :app:lintDebug --warning-mode all

clean:
	./gradlew clean

verify: clean lint test build
	@echo "Verification complete. Running layout check..."
	@if command -v android >/dev/null 2>&1 && [ -x "$(ADB)" ] && "$(ADB)" get-state >/dev/null 2>&1; then \
		$(MAKE) layout; \
	else \
		echo "Layout check skipped (no device connected)"; \
	fi

ci-verify:
	./gradlew :app:lintDebug :app:testDebugUnitTest --warning-mode all

check-updates:
	./gradlew dependencyUpdates --no-configuration-cache --no-parallel

AVD_NAME ?= small_phone
AVD_DEVICE ?= small_phone
AVD_CORES ?= 2
AVD_RAM ?= 3072
SYS_IMG_37 := system-images;android-37.0;google_apis_ps16k;x86_64

emulator:
	@echo "Starting emulator ($(AVD_NAME))..."
	@./gradlew --stop >/dev/null 2>&1 || true
	@if ! android emulator list | grep -qx "$(AVD_NAME)"; then \
		echo "no" | "$(AVDMANAGER)" create avd -n "$(AVD_NAME)" -k "$(SYS_IMG_37)" -d "$(AVD_DEVICE)" --force; \
		if [ -d "$$HOME/.config/.android/avd/$(AVD_NAME).avd" ]; then \
			mkdir -p "$$HOME/.android/avd"; \
			rm -rf "$$HOME/.android/avd/$(AVD_NAME).avd" "$$HOME/.android/avd/$(AVD_NAME).ini"; \
			ln -s "$$HOME/.config/.android/avd/$(AVD_NAME).avd" "$$HOME/.android/avd/$(AVD_NAME).avd"; \
			ln -s "$$HOME/.config/.android/avd/$(AVD_NAME).ini" "$$HOME/.android/avd/$(AVD_NAME).ini"; \
		fi; \
	fi
	@if ! ps -ef | grep -q "[q]emu-system.*@$(AVD_NAME)"; then \
		CFG="$$HOME/.android/avd/$(AVD_NAME).avd/config.ini"; \
		if [ -f "$$CFG" ]; then \
			sed -i '/^hw\.cpu\.ncore=/d; /^hw\.gpu\.enabled=/d; /^hw\.gpu\.mode=/d; /^hw\.ramSize=/d; /^showDeviceFrame=/d; /^hw\.lcd\.vsync=/d; /^hw\.camera\.back=/d; /^hw\.camera\.front=/d; /^hw\.gps=/d; /^hw\.accelerometer=/d; /^hw\.accelerometer_uncalibrated=/d; /^hw\.gyroscope=/d; /^hw\.sensors\.gyroscope_uncalibrated=/d; /^hw\.sensors\.magnetic_field=/d; /^hw\.sensors\.magnetic_field_uncalibrated=/d; /^hw\.sensors\.orientation=/d; /^hw\.sensors\.proximity=/d; /^hw\.sensors\.pressure=/d; /^hw\.sensors\.humidity=/d; /^hw\.sensors\.temperature=/d' "$$CFG"; \
			printf 'hw.cpu.ncore=%s\nhw.gpu.enabled=yes\nhw.gpu.mode=swiftshader\nhw.ramSize=%s\nshowDeviceFrame=no\nhw.lcd.vsync=30\nhw.camera.back=none\nhw.camera.front=none\nhw.gps=no\nhw.accelerometer=no\nhw.accelerometer_uncalibrated=no\nhw.gyroscope=no\nhw.sensors.gyroscope_uncalibrated=no\nhw.sensors.magnetic_field=no\nhw.sensors.magnetic_field_uncalibrated=no\nhw.sensors.orientation=no\nhw.sensors.proximity=no\nhw.sensors.pressure=no\nhw.sensors.humidity=no\nhw.sensors.temperature=no\n' "$(AVD_CORES)" "$(AVD_RAM)" >> "$$CFG"; \
		fi; \
	fi
	android emulator start "$(AVD_NAME)" || ps -ef | grep -q "[q]emu-system.*@$(AVD_NAME)"
	@"$(ADB)" wait-for-device
	@i=0; while [ "$$i" -lt 150 ]; do \
		if [ "$$("$(ADB)" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && \
		   "$(ADB)" shell settings get global device_provisioned >/dev/null 2>&1; then \
			break; \
		fi; \
		sleep 2; \
		i=$$((i+1)); \
	done
	@"$(ADB)" shell settings put global hide_error_dialogs 0
	@"$(ADB)" shell settings put secure anr_show_background 0
	@"$(ADB)" shell settings put secure show_first_crash_dialog 0
	@"$(ADB)" shell settings put global disable_window_blurs 1
	@"$(ADB)" shell settings put global window_animation_scale 0
	@"$(ADB)" shell settings put global transition_animation_scale 0
	@"$(ADB)" shell settings put global animator_duration_scale 0
	@"$(ADB)" shell svc bluetooth disable >/dev/null 2>&1 || true
	@"$(ADB)" shell pm disable-user --user 0 com.google.android.googlequicksearchbox >/dev/null 2>&1 || true
	@"$(ADB)" shell pm disable-user --user 0 com.google.android.as >/dev/null 2>&1 || true
	@"$(ADB)" shell pm disable-user --user 0 com.google.android.tts >/dev/null 2>&1 || true
	@"$(ADB)" shell pm disable-user --user 0 com.google.android.apps.wellbeing >/dev/null 2>&1 || true
	@"$(ADB)" shell pm disable-user --user 0 com.google.android.apps.photos >/dev/null 2>&1 || true
	@"$(ADB)" shell pm disable-user --user 0 com.google.android.settings.intelligence >/dev/null 2>&1 || true
	@"$(ADB)" shell pm disable-user --user 0 com.google.android.apps.restore >/dev/null 2>&1 || true
	@"$(ADB)" shell pm disable-user --user 0 com.android.chrome >/dev/null 2>&1 || true
	@i=0; while [ "$$i" -lt 60 ]; do \
		if "$(ADB)" shell 'dumpsys window windows' 2>/dev/null | grep -q "mCurrentFocus"; then \
			break; \
		fi; \
		sleep 2; \
		i=$$((i+1)); \
	done
	@i=0; while [ "$$i" -lt 10 ] && "$(ADB)" shell 'dumpsys window windows' 2>/dev/null | grep -q "Application Not Responding"; do \
		android input tap --idle-interval=0 --match=first "id=android:id/aerr_wait" >/dev/null 2>&1 || \
			"$(ADB)" shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true; \
		sleep 1; \
		i=$$((i+1)); \
	done

stop-emulator:
	@echo "Stopping emulator..."
	android emulator stop "$(AVD_NAME)"

run: build
	@echo "Deploying and running application..."
	android run --apks=app/build/outputs/apk/debug/app-debug.apk --activity=com.yuval.podcasts.MainActivity

describe:
	android describe

layout:
	android layout --pretty

screenshot:
	android screen capture -o docs/images/latest_screen.png

benchmark-run:
	./gradlew :benchmark:connectedBenchmarkAndroidTest
