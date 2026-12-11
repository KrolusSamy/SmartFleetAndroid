#include <Arduino.h>
#include <NimBLEDevice.h>

// Bench-test peripheral for the Smart Fleet Android application.
// Integrate these characteristics/callbacks into the vehicle firmware before road use;
// this standalone sketch deliberately simulates DRIVE telemetry and has no OBD/GPS inputs.

static const char* CAR_NUMBER = "NU-001"; // Change to the assigned car number.
static const char* FW_VERSION = "SF-ESP32-2.1-BLE-TEST";
static const char* SERVICE_UUID     = "6e3c0001-8b7a-4c1d-9f2e-5a3b1c0d5f01";
static const char* LIVE_UUID        = "6e3c0002-8b7a-4c1d-9f2e-5a3b1c0d5f01";
static const char* GPS_UUID         = "6e3c0003-8b7a-4c1d-9f2e-5a3b1c0d5f01";
static const char* DRIVER_UUID      = "6e3c0004-8b7a-4c1d-9f2e-5a3b1c0d5f01";
static const char* EVENT_UUID       = "6e3c0005-8b7a-4c1d-9f2e-5a3b1c0d5f01";
static const char* INFO_UUID        = "6e3c0006-8b7a-4c1d-9f2e-5a3b1c0d5f01";
static const char* PHONE_USAGE_UUID = "6e3c0007-8b7a-4c1d-9f2e-5a3b1c0d5f01";

NimBLECharacteristic* liveCharacteristic = nullptr;
NimBLECharacteristic* eventCharacteristic = nullptr;
volatile bool clientConnected = false;
unsigned long lastLiveMs = 0;

class ServerCallbacks : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer*, NimBLEConnInfo&) override {
    clientConnected = true;
    Serial.println("Android phone connected");
  }
  void onDisconnect(NimBLEServer*, NimBLEConnInfo&, int) override {
    clientConnected = false;
    Serial.println("Android phone disconnected; advertising again");
    NimBLEDevice::startAdvertising();
  }
};

class IncomingCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* characteristic, NimBLEConnInfo&) override {
    std::string value = characteristic->getValue();
    String payload(value.c_str());
    if (characteristic->getUUID() == NimBLEUUID(GPS_UUID)) {
      Serial.print("PHONE GPS JSON: ");
      Serial.println(payload);
      // Vehicle firmware integration point: validate timestamp/accuracy and feed phone GPS fallback.
    } else if (characteristic->getUUID() == NimBLEUUID(PHONE_USAGE_UUID)) {
      Serial.print("PHONE USAGE JSON: ");
      Serial.println(payload);
      // Vehicle firmware integration point: forward/store event as required by the product.
    } else if (characteristic->getUUID() == NimBLEUUID(DRIVER_UUID)) {
      Serial.print("DRIVER JSON: ");
      Serial.println(payload);
      // Vehicle firmware integration point: associate the connected driver with this trip.
    }
  }
};

void setup() {
  Serial.begin(115200);
  delay(500);
  const String advertisedName = String("SmartFleet-") + CAR_NUMBER;
  NimBLEDevice::init(advertisedName.c_str());
  NimBLEDevice::setMTU(517);

  NimBLEServer* server = NimBLEDevice::createServer();
  server->setCallbacks(new ServerCallbacks());
  NimBLEService* service = server->createService(SERVICE_UUID);

  IncomingCallbacks* incoming = new IncomingCallbacks();
  NimBLECharacteristic* gps = service->createCharacteristic(
    GPS_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  gps->setCallbacks(incoming);

  NimBLECharacteristic* driver = service->createCharacteristic(
    DRIVER_UUID, NIMBLE_PROPERTY::WRITE);
  driver->setCallbacks(incoming);

  liveCharacteristic = service->createCharacteristic(
    LIVE_UUID, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  liveCharacteristic->setValue("{\"car\":\"NU-001\",\"st\":\"PARK\",\"spd\":0,\"warn\":\"\",\"psrc\":\"PHONE\"}");

  eventCharacteristic = service->createCharacteristic(
    EVENT_UUID, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  eventCharacteristic->setValue("{}");

  NimBLECharacteristic* info = service->createCharacteristic(INFO_UUID, NIMBLE_PROPERTY::READ);
  String infoJson = String("{\"car\":\"") + CAR_NUMBER + "\",\"fw\":\"" + FW_VERSION + "\",\"proto\":1}";
  info->setValue(infoJson.c_str());

  NimBLECharacteristic* phoneUsage = service->createCharacteristic(
    PHONE_USAGE_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  phoneUsage->setCallbacks(incoming);

  service->start();
  NimBLEAdvertising* advertising = NimBLEDevice::getAdvertising();
  advertising->addServiceUUID(SERVICE_UUID);
  advertising->setName(advertisedName.c_str());
  advertising->start();
  Serial.println("Smart Fleet BLE bench firmware ready");
  Serial.println(advertisedName);
  Serial.println("Type DRIVE or PARK in serial monitor to change simulated LIVE state.");
}

void loop() {
  // Bench simulation only. Replace with actual OBD/vehicle telemetry in the car firmware.
  static bool simulatedDrive = false;
  if (Serial.available()) {
    String command = Serial.readStringUntil('\n');
    command.trim(); command.toUpperCase();
    if (command == "DRIVE") simulatedDrive = true;
    if (command == "PARK") simulatedDrive = false;
    if (command == "CRASH" && clientConnected) {
      eventCharacteristic->setValue("{\"id\":1,\"type\":\"CRASH\",\"sub\":\"\",\"sev\":3,\"peak\":5.2,\"pose\":\"UPRIGHT\"}");
      eventCharacteristic->notify();
    }
  }

  if (clientConnected && millis() - lastLiveMs >= 1000) {
    lastLiveMs = millis();
    String live = String("{\"car\":\"") + CAR_NUMBER + "\",\"st\":\"" +
      (simulatedDrive ? "DRIVE" : "PARK") + "\",\"obd\":\"OK\",\"dbg\":0,\"indoor\":0,\"in_car\":1,\"spd\":" +
      (simulatedDrive ? "25" : "0") + ",\"rpm\":" + (simulatedDrive ? "1500" : "0") +
      ",\"cool\":85,\"psrc\":\"PHONE\",\"rev\":0,\"crash\":0,\"warn\":\"\"}";
    liveCharacteristic->setValue(live.c_str());
    liveCharacteristic->notify();
  }
  delay(10);
}
