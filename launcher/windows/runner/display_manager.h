// SPDX-License-Identifier: GPL-3.0-only
#ifndef RUNNER_DISPLAY_MANAGER_H_
#define RUNNER_DISPLAY_MANAGER_H_

#include <windows.h>

#include <cstdint>
#include <map>
#include <string>
#include <vector>

struct DisplayModeEntry {
  int width = 0;
  int height = 0;
  int refresh_hz = 60;
};

struct DisplayInfoEntry {
  std::string device_name;
  std::string friendly_name;
  bool primary = false;
  bool is_virtual = false;
  int current_width = 0;
  int current_height = 0;
  int current_hz = 60;
  std::vector<DisplayModeEntry> modes;
};

struct HardwareTelemetrySnapshot {
  int cpu_percent = -1;
  int64_t memory_used_mb = 0;
  int64_t memory_total_mb = 0;
  std::string gpu_name;
  int64_t uptime_seconds = 0;
};

struct AudioOutputEntry {
  int id = 0;
  std::string name;
  bool is_virtual = false;
};

class DisplayManager {
 public:
  std::vector<DisplayInfoEntry> ListDisplays() const;
  bool SetResolution(const std::string& device_name,
                     int width,
                     int height,
                     int refresh_hz);
  bool RestoreAll();
  bool HasSavedSnapshots() const { return !saved_originals_.empty(); }

  HardwareTelemetrySnapshot ReadHardwareTelemetry();
  static std::vector<AudioOutputEntry> ListAudioOutputs();
  static bool TriggerSendSas();

 private:
  std::map<std::wstring, DEVMODEW> saved_originals_;
  uint64_t last_idle_time_ = 0;
  uint64_t last_kernel_time_ = 0;
  uint64_t last_user_time_ = 0;
  bool has_cpu_sample_ = false;
};

#endif  // RUNNER_DISPLAY_MANAGER_H_
