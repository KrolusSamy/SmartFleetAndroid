#include <Arduino.h>
#include <NimBLEDevice.h>

// SmartFleet one-way BLE bench receiver for ESP32 DevKit V1.
// The phone writes GPS and PHONE_USAGE JSON to this ESP32.
// This firmware sends NO LIVE data, events, notifications, or reads to the phone.

static const char* CAR_NUMBER = "NU-001"; // Must match the vehicle number in SmartFleet Driver.
static const char* SERVICE_UUID = "6e3c0001-8b7a-4c1d-9f2e-5a3b1c0d5f01";
static const char* GPS_UUID = "6e3c0003-8b7a-4c1d-9f2e-5a3b1c0d5f01";
static const char* PHONE_USAGE_UUID = "6e3c0007-8b7a-4c1d-9f2e-5a3b1c0d5f01";
// Prototype road-context UUID. Match this in the ESP32-C6 production GATT server.
static const char* ROAD_CONTEXT_UUID = "6e3c0008-8b7a-4c1d-9f2e-5a3b1c0d5f01";

class ServerCallbacks : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer*, NimBLEConnInfo&) override {
    Serial.println();
    Serial.println("[BLE] SmartFleet Android connected.");
    Serial.println("[BLE] Direction: PHONE -> ESP32 only.");
  }

  void onDisconnect(NimBLEServer*, NimBLEConnInfo&, int) override {
    Serial.println("[BLE] Phone disconnected. Restarting advertisement...");
    NimBLEDevice::startAdvertising();
  }
};

// Extract a JSON string field and decode common escaped characters.
String getJsonStringField(const String& json, const char* fieldName) {
  const String key = String("\"") + fieldName + "\"";
  const int keyPosition = json.indexOf(key);
  if (keyPosition < 0) return "";

  const int colonPosition = json.indexOf(':', keyPosition + key.length());
  if (colonPosition < 0) return "";

  const int quotePosition = json.indexOf('"', colonPosition + 1);
  if (quotePosition < 0) return "";

  String result;
  bool escaped = false;
  for (int i = quotePosition + 1; i < json.length(); ++i) {
    const char ch = json[i];

    if (escaped) {
      switch (ch) {
        case '"': result += '"'; break;
        case '\\': result += '\\'; break;
        case '/': result += '/'; break;
        case 'n': result += '\n'; break;
        case 'r': result += '\r'; break;
        case 't': result += '\t'; break;
        default: result += ch; break;
      }
      escaped = false;
    } else if (ch == '\\') {
      escaped = true;
    } else if (ch == '"') {
      return result;
    } else {
      result += ch;
    }
  }
  return "";
}

class IncomingWriteCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* characteristic, NimBLEConnInfo&) override {
    const std::string value = characteristic->getValue();
    if (value.empty()) return;

    const std::string uuid = characteristic->getUUID().toString();
    if (uuid == NimBLEUUID(GPS_UUID).toString()) {
      Serial.println();
      Serial.printf("[RX GPS] %u bytes\n", static_cast<unsigned>(value.size()));
      Serial.write(reinterpret_cast<const uint8_t*>(value.data()), value.size());
      Serial.println();
      Serial.println("----------------------------------------");
    } else if (uuid == NimBLEUUID(ROAD_CONTEXT_UUID).toString()) {
      if (value.size() != 5) {
        Serial.println("[RX ROAD_CONTEXT] Invalid packet length");
        return;
      }
      const uint16_t limitKmh =
          static_cast<uint8_t>(value[0]) |
          (static_cast<uint16_t>(static_cast<uint8_t>(value[1])) << 8);
      const uint8_t source = static_cast<uint8_t>(value[2]);
      const uint8_t flags = static_cast<uint8_t>(value[3]);
      const uint8_t sequence = static_cast<uint8_t>(value[4]);

      Serial.print("[ROAD] ");
      if (limitKmh == 0) Serial.print("Speed limit: UNKNOWN");
      else {
        Serial.print("Speed limit: ");
        Serial.print(limitKmh);
        Serial.print(" km/h");
      }
      Serial.print(" | source=");
      if (source == 1) Serial.print("OSM");
      else if (source == 2) Serial.print("ADMIN");
      else Serial.print("UNKNOWN");
      Serial.print(" | restricted=");
      Serial.print((flags & 0x01) ? "YES" : "NO");
      Serial.print(" | overspeed=");
      Serial.print((flags & 0x02) ? "YES" : "NO");
      Serial.print(" | stale=");
      Serial.print((flags & 0x04) ? "YES" : "NO");
      Serial.print(" | seq=");
      Serial.println(sequence);
    } else if (uuid == NimBLEUUID(PHONE_USAGE_UUID).toString()) {
      const String json = String(value.c_str());
      const String eventType = getJsonStringField(json, "type");
      String appName = getJsonStringField(json, "label");

      // Fall back to the package name when Android cannot resolve a readable label.
      if (appName.length() == 0) {
        appName = getJsonStringField(json, "app");
      }

      if (eventType == "APP_OPEN") {
        // One app name, by itself, immediately when the app opens.
        if (appName.length() > 0) Serial.println(appName);
      } else if (eventType == "APP_ACTIVE") {
        // Heartbeat confirms the app is still foreground. Keep Serial Monitor uncluttered.
      } else if (eventType == "APP_CLOSED") {
        Serial.print("APP CLOSED: ");
        Serial.println(appName.length() > 0 ? appName : "Unknown app");
      } else if (eventType == "NO_APP_OPEN") {
        Serial.println("NO APP OPEN");
      } else if (eventType == "PHONE_CLOSED") {
        Serial.println("PHONE CLOSED");
      } else if (eventType == "PHONE_OPENED") {
        Serial.println("PHONE OPENED");
      } else if (appName.length() > 0) {
        // Backward compatibility with the earlier PHONE_USE payload.
        Serial.println(appName);
      }
    }
  }
};

void setup() {
  Serial.begin(115200);
  delay(500);

  const String deviceName = String("SmartFleet-") + CAR_NUMBER;
  NimBLEDevice::init(deviceName.c_str());
  NimBLEDevice::setMTU(517);

  NimBLEServer* server = NimBLEDevice::createServer();
  server->setCallbacks(new ServerCallbacks());

  NimBLEService* service = server->createService(SERVICE_UUID);
  IncomingWriteCallbacks* writeCallbacks = new IncomingWriteCallbacks();

  // Phone -> ESP32 only. No READ or NOTIFY properties are exposed.
  NimBLECharacteristic* gps = service->createCharacteristic(
    GPS_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR
  );
  gps->setCallbacks(writeCallbacks);

  NimBLECharacteristic* phoneUsage = service->createCharacteristic(
    PHONE_USAGE_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR
  );
  phoneUsage->setCallbacks(writeCallbacks);

  NimBLECharacteristic* roadContext = service->createCharacteristic(
    ROAD_CONTEXT_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR
  );
  roadContext->setCallbacks(writeCallbacks);

  service->start();

  // Advertise the service in the primary packet and full name in scan response.
  NimBLEAdvertisementData advertisementData;
  advertisementData.addServiceUUID(NimBLEUUID(SERVICE_UUID));

  NimBLEAdvertisementData scanResponseData;
  scanResponseData.setName(deviceName.c_str());

  NimBLEAdvertising* advertising = NimBLEDevice::getAdvertising();
  advertising->setAdvertisementData(advertisementData);
  advertising->setScanResponseData(scanResponseData);
  const bool started = advertising->start();

  Serial.println("========================================");
  Serial.println(" SmartFleet ESP32 DevKit V1 - SEND ONLY");
  Serial.println("========================================");
  Serial.print("[BLE] Device name: ");
  Serial.println(deviceName);
  Serial.print("[BLE] Service UUID: ");
  Serial.println(SERVICE_UUID);
  Serial.print("[BLE] Advertising started: ");
  Serial.println(started ? "YES" : "NO");
  Serial.println("[BLE] Waiting for phone GPS and PHONE_USAGE writes...");
  Serial.println("[BLE] No vehicle data is sent back to the phone.");
}

void loop() {
  // Passive receiver: the Android app controls which data it sends.
  delay(20);
}
