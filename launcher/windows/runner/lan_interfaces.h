#ifndef RUNNER_LAN_INTERFACES_H_
#define RUNNER_LAN_INTERFACES_H_

#include <string>
#include <vector>

struct LanInterfaceAddress {
  std::string address;
  int prefix_length;
};

struct WiredAdapterMac {
  std::string name;
  std::string mac;
};

// Read currently active physical LAN interfaces. Does not send traffic.
std::vector<LanInterfaceAddress> ActiveLanInterfaceAddresses();

// Read active physical wired Ethernet adapter MAC addresses for WOL setup.
std::vector<WiredAdapterMac> ActiveWiredMacAddresses();

#endif  // RUNNER_LAN_INTERFACES_H_
