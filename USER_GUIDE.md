# AstroCameraRemote: User Guide

AstroCameraRemote is a wireless astrophotography system for Android that allows you to control a camera mounted on a telescope remotely using a second Android device. This guide provides step-by-step instructions on setting up and operating the system.

---

## 1. Prerequisites & Preparation

To use the system, you will need:
1. **Two Android Devices**:
   * **Imager Device (Server)**: A phone with a good camera, mounted to your telescope eyepiece or prime focus adapter.
   * **Controller Device (Client)**: A phone or tablet you hold in your hand to control the telescope camera.
2. **Network Connection**: Both devices must be on the same local area network (LAN).
   * **In the field (Recommended)**: Enable a portable **Wi-Fi Hotspot** on one device and connect the other device to it. No internet access is required.
   * **At home**: Connect both devices to the same home Wi-Fi network.

---

## 2. Setting Up Permissions & Night Vision

1. Launch **AstroCameraRemote** on both devices.
2. Grant the requested permissions:
   * **Camera**: Required on the Imager device to capture images.
   * **Location**: Required for Wi-Fi/Network Service Discovery (NSD).
   * **Foreground Service**: Keeps the server running in the background.
3. **Preserve Your Night Vision**: If you are outdoors under a dark sky, toggle the **Red Night Mode** switch at the top of the main screen. This will apply an astronomy-friendly red-and-black theme across the user interface.

---

## 3. Step-by-Step Operations

![AstroCameraRemote Home Screen](docs/images/home_ui_mockup.png)


### Step 3.1: Start the Imager (Telescope Device)
1. On the device attached to your telescope, tap **Imager Mode** on the home screen.
2. The server will start automatically:
   * You will see the local IP address and port displayed (e.g., `IP Address: 192.168.43.1:8080`).
   * The text field will read: *"Listening for remote WebSocket connection..."*
   * A persistent system notification will appear to prevent Android from shutting down the app in the background.
3. Secure the phone to your telescope mount.

### Step 3.2: Start the Controller (Handheld Device)
1. On your handheld device, tap **Controller Mode** on the home screen.
2. The app will automatically begin scanning the network for active Imagers.
3. Locate your Imager under **Discovered Servers** (it will appear as `AstroCamera-[DeviceModel]`) and tap on it.
4. Once connected:
   * The discovery screen will disappear.
   * The live view preview stream will begin rendering.
   * Telemetry data (battery percentage and remaining storage space) will be displayed at the top.

---

## 4. Using the Controller Interface

```
+--------------------------------------------------------+
| Astro Controller   [ Batt: 85% | Storage: 12.4 GB ]   |
| Status: Idle                                           |
+--------------------------------------------------------+
|                                                        |
|                 LIVE PREVIEW AREA                      |
|          (Tap on a star to open Zoom Loupe)            |
|                                                        |
+--------------------------------------------------------+
|  [ ZOOM LOUPE ]  | Focus: [ -0.1 ] [-0.01] 1.25 [+0.01] [+0.1] |
|  Crop view of    |                                     |
|  selected star   | Focus Slider:  o-----------------   |
+------------------+-------------------------------------+
| Shutter: [ 1/2s  ] v | ISO: [ 800  ] v | [x] Capture RAW|
|                                                        |
| [ TRIGGER SINGLE ]    |  Count: [ 10 ]  Delay: [ 5 ]s  |
|                       |  [ START SEQUENCE ]             |
+--------------------------------------------------------+
```

![AstroCameraRemote Controller UI](docs/images/controller_ui_mockup.png)

### 4.1 Live Framing & Focusing
* **Star Selection & Zoom Loupe**: Tapping on the live preview screen will place a focus box over the tapped location. A dedicated **Zoom Loupe** panel will appear, displaying a close-up cropped view of that exact area. Use this to monitor a bright star while focusing.
* **Manual Focus Adjustment**: 
  * Use the **Focus Slider** to sweep through focus distances (from `0.0` for infinity to `10.0` for macro).
  * Use the fine-adjustment buttons (`-0.01` / `+0.01`) or coarse-adjustment buttons (`-0.1` / `+0.1`) to tweak the focus until the star in the Zoom Loupe is as small and sharp as possible.

### 4.2 Adjusting Exposure Parameters
* **Shutter Speed**: Select your exposure length from the shutter speed dropdown (ranging from `1/1000s` for bright targets up to `30s` for deep-sky objects).
* **ISO**: Select the sensor sensitivity from the ISO dropdown (typically `800` or `1600` is a good balance for astrophotography without excess noise).
* **Capture Format**: Check the **Capture RAW** box if your device supports capturing RAW (DNG) files to retain maximum image detail for post-processing.

### 4.3 Triggering Captures
* **Single Capture**: Tap the **Trigger Single** button. The status bar will show *"Exposing image..."* and will notify you when the capture is saved.
* **Sequence Capture (Intervalometer)**: 
  * Set the **Count** (number of images to take, e.g., `20`).
  * Set the **Delay** (cooling time between exposures in seconds, e.g., `5`).
  * Tap **Start Sequence**. The Imager will run through the sequence automatically, updating the Controller with the progress of each frame (e.g., *"Sequence: Exposing 3/20..."*).
  * To interrupt a running sequence, tap **Cancel Sequence**.

---

## 5. Downloading Captured Images

All photos are stored locally on the Imager device in the directory:
`/Android/data/com.anzym.astrocamera/files/astrophotos/`

You can retrieve these images wirelessly:
* **Gallery List**: Query the gallery metadata endpoint using a web browser on your network at:
  `http://[IMAGER_IP]:8080/gallery`
* **Download File**: Download any image file directly using the URL:
  `http://[IMAGER_IP]:8080/download/[FILENAME]`
  *(Replace `[FILENAME]` with the image name retrieved from the gallery, e.g., `IMG_1716654032000.dng`)*
