#include "flutter_window.h"

#include <shlobj.h>

#include <shellapi.h>
#include <wincred.h>

#include <cstdint>
#include <optional>
#include <string>

#include "lan_interfaces.h"
#include "moonlight_shortcut.h"
#include "resource.h"
#include "sunshine_session.h"
#include "utils.h"

#include "flutter/generated_plugin_registrant.h"

namespace {
constexpr UINT kTrayMessage = WM_APP + 1;
constexpr UINT kShowMessage = WM_APP + 2;
constexpr wchar_t kCredentialName[] = L"LULU Remote/Sunshine host";

NOTIFYICONDATAW TrayIcon(HWND window) {
  NOTIFYICONDATAW icon{};
  icon.cbSize = sizeof(icon);
  icon.hWnd = window;
  icon.uID = 1;
  return icon;
}
}  // namespace

FlutterWindow::FlutterWindow(const flutter::DartProject& project, bool start_in_tray)
    : start_in_tray_(start_in_tray), project_(project) {}

FlutterWindow::~FlutterWindow() {}

bool FlutterWindow::OnCreate() {
  if (!Win32Window::OnCreate()) {
    return false;
  }

  RECT frame = GetClientArea();

  // The size here must match the window dimensions to avoid unnecessary surface
  // creation / destruction in the startup path.
  flutter_controller_ = std::make_unique<flutter::FlutterViewController>(
      frame.right - frame.left, frame.bottom - frame.top, project_);
  // Ensure that basic setup of the controller was successful.
  if (!flutter_controller_->engine() || !flutter_controller_->view()) {
    return false;
  }
  RegisterPlugins(flutter_controller_->engine());
  SetChildContent(flutter_controller_->view()->GetNativeWindow());

  taskbar_created_ = ::RegisterWindowMessageW(L"TaskbarCreated");
  tray_added_ = AddTrayIcon();
  tray_channel_ = std::make_unique<flutter::MethodChannel<flutter::EncodableValue>>(
      flutter_controller_->engine()->messenger(), "lulu/host_tray",
      &flutter::StandardMethodCodec::GetInstance());
  tray_channel_->SetMethodCallHandler([this](const auto& call, auto result) {
    HandleTrayCall(call, std::move(result));
  });
  flutter_controller_->engine()->SetNextFrameCallback([this]() {
    if (!start_in_tray_ || !tray_added_) Show();
  });

  // Flutter can complete the first frame before the "show window" callback is
  // registered. The following call ensures a frame is pending to ensure the
  // window is shown. It is a no-op if the first frame hasn't completed yet.
  flutter_controller_->ForceRedraw();

  return true;
}

void FlutterWindow::OnDestroy() {
  display_manager_.RestoreAll();
  privacy_screen_.Hide();
  if (tray_channel_) {
    tray_channel_->SetMethodCallHandler(nullptr);
    tray_channel_.reset();
  }
  if (flutter_controller_) {
    flutter_controller_ = nullptr;
  }

  Win32Window::OnDestroy();
}

LRESULT
FlutterWindow::MessageHandler(HWND hwnd, UINT const message,
                              WPARAM const wparam,
                              LPARAM const lparam) noexcept {
  if (message == WM_DESTROY && tray_added_) {
    auto icon = TrayIcon(hwnd);
    ::Shell_NotifyIconW(NIM_DELETE, &icon);
    tray_added_ = false;
  }
  if (message == PrivacyScreen::kDismissedMessage) {
    if (tray_channel_) {
      tray_channel_->InvokeMethod("privacyScreenDismissed",
          std::make_unique<flutter::EncodableValue>(static_cast<int32_t>(wparam)));
    }
    return 0;
  }
  if (message == kShowMessage) {
    ShowApp();
    return 0;
  }
  if (message == taskbar_created_ && taskbar_created_ != 0) {
    tray_added_ = AddTrayIcon();
    if (!tray_added_) ShowApp();
    return 0;
  }
  if (message == WM_CLOSE && tray_added_) {
    ::ShowWindow(hwnd, SW_HIDE);
    if (prompt_open_) tray_channel_->InvokeMethod("dismissPrompt", nullptr);
    return 0;
  }
  if (message == kTrayMessage) {
    if (lparam == WM_LBUTTONUP) ShowApp();
    if (lparam == WM_RBUTTONUP) {
      const HMENU menu = ::CreatePopupMenu();
      if (!menu) return 0;
      ::AppendMenuW(menu, MF_STRING, 1, L"\u6253\u5f00\u5F3A\u54E5\u8FDC\u7A0B");
      ::AppendMenuW(menu, MF_STRING, 2, L"\u9000\u51fa");
      POINT cursor{};
      ::GetCursorPos(&cursor);
      ::SetForegroundWindow(hwnd);
      const auto choice = ::TrackPopupMenu(menu, TPM_RETURNCMD | TPM_RIGHTBUTTON,
          cursor.x, cursor.y, 0, hwnd, nullptr);
      ::DestroyMenu(menu);
      ::PostMessageW(hwnd, WM_NULL, 0, 0);
      if (choice == 1) ShowApp();
      if (choice == 2) ::DestroyWindow(hwnd);
    }
    return 0;
  }
  // Give Flutter, including plugins, an opportunity to handle window messages.
  if (flutter_controller_) {
    std::optional<LRESULT> result =
        flutter_controller_->HandleTopLevelWindowProc(hwnd, message, wparam,
                                                      lparam);
    if (result) {
      return *result;
    }
  }

  switch (message) {
    case WM_FONTCHANGE:
      flutter_controller_->engine()->ReloadSystemFonts();
      break;
  }

  return Win32Window::MessageHandler(hwnd, message, wparam, lparam);
}


bool FlutterWindow::AddTrayIcon() {
  auto icon = TrayIcon(GetHandle());
  icon.uFlags = NIF_ICON | NIF_MESSAGE | NIF_TIP;
  icon.uCallbackMessage = kTrayMessage;
  icon.hIcon = ::LoadIconW(::GetModuleHandleW(nullptr), MAKEINTRESOURCEW(IDI_APP_ICON));
  wcscpy_s(icon.szTip, L"\u5F3A\u54E5\u8FDC\u7A0B");
  return ::Shell_NotifyIconW(NIM_ADD, &icon) != FALSE;
}

void FlutterWindow::ShowApp() {
  ::ShowWindow(GetHandle(), SW_RESTORE);
  ::SetForegroundWindow(GetHandle());
}

void FlutterWindow::HandleTrayCall(
    const flutter::MethodCall<flutter::EncodableValue>& call,
    std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>> result) {
  const auto& method = call.method_name();
  if (method == "moonlightStartMenuTargets") {
    flutter::EncodableList paths;
    for (const auto& path : MoonlightStartMenuTargets()) {
      paths.emplace_back(Utf8FromUtf16(path.c_str()));
    }
    result->Success(flutter::EncodableValue(paths));
  } else if (method == "sunshineStreaming") {
    const auto streaming = SunshineStreaming();
    if (streaming) result->Success(flutter::EncodableValue(*streaming));
    else result->Success();
  } else if (method == "lockAfterStream") {
    // Do not lock if another stream started while Dart was reading settings.
    // The tray runner lives in the interactive user's Windows session, and
    // can call the supported API directly (no rundll32 signature mismatch).
    if (SunshineStreaming() == std::optional<bool>(false)) {
      ::LockWorkStation();
    }
    result->Success();
  } else if (method == "lockNow") {
    result->Success(flutter::EncodableValue(::LockWorkStation() != FALSE));
  } else if (method == "sessionLocked") {
    HDESK desktop = ::OpenInputDesktop(0, FALSE, DESKTOP_READOBJECTS);
    if (!desktop) {
      // ERROR_ACCESS_DENIED on OpenInputDesktop indicates the secure Winlogon
      // lock/UAC desktop is active in this interactive session.
      const DWORD err = ::GetLastError();
      if (err == ERROR_ACCESS_DENIED) {
        result->Success(flutter::EncodableValue(true));
      } else {
        result->Success();
      }
      return;
    }
    wchar_t name[128] = {};
    DWORD needed = 0;
    const BOOL ok = ::GetUserObjectInformationW(
        desktop, UOI_NAME, name, sizeof(name), &needed);
    ::CloseDesktop(desktop);
    if (!ok) {
      result->Success();
      return;
    }
    result->Success(flutter::EncodableValue(_wcsicmp(name, L"Default") != 0));
  } else if (method == "listDisplays") {
    flutter::EncodableList list;
    for (const auto& display : display_manager_.ListDisplays()) {
      flutter::EncodableList modes;
      for (const auto& m : display.modes) {
        modes.emplace_back(flutter::EncodableMap{
            {flutter::EncodableValue("width"), flutter::EncodableValue(m.width)},
            {flutter::EncodableValue("height"), flutter::EncodableValue(m.height)},
            {flutter::EncodableValue("refreshHz"), flutter::EncodableValue(m.refresh_hz)},
        });
      }
      list.emplace_back(flutter::EncodableMap{
          {flutter::EncodableValue("deviceName"), flutter::EncodableValue(display.device_name)},
          {flutter::EncodableValue("friendlyName"), flutter::EncodableValue(display.friendly_name)},
          {flutter::EncodableValue("primary"), flutter::EncodableValue(display.primary)},
          {flutter::EncodableValue("isVirtual"), flutter::EncodableValue(display.is_virtual)},
          {flutter::EncodableValue("currentWidth"), flutter::EncodableValue(display.current_width)},
          {flutter::EncodableValue("currentHeight"), flutter::EncodableValue(display.current_height)},
          {flutter::EncodableValue("currentHz"), flutter::EncodableValue(display.current_hz)},
          {flutter::EncodableValue("supportedModes"), flutter::EncodableValue(modes)},
      });
    }
    result->Success(flutter::EncodableValue(flutter::EncodableMap{
        {flutter::EncodableValue("displays"), flutter::EncodableValue(list)},
        {flutter::EncodableValue("hasSavedSnapshot"),
         flutter::EncodableValue(display_manager_.HasSavedSnapshots())},
    }));
  } else if (method == "setDisplayResolution") {
    const auto* args = call.arguments() ?
        std::get_if<flutter::EncodableMap>(call.arguments()) : nullptr;
    if (!args) {
      result->Error("display_arguments");
      return;
    }
    const auto dev_it = args->find(flutter::EncodableValue("deviceName"));
    const auto w_it = args->find(flutter::EncodableValue("width"));
    const auto h_it = args->find(flutter::EncodableValue("height"));
    const auto hz_it = args->find(flutter::EncodableValue("refreshHz"));
    const auto* dev = dev_it == args->end() ? nullptr : std::get_if<std::string>(&dev_it->second);
    const auto* w = w_it == args->end() ? nullptr : std::get_if<int32_t>(&w_it->second);
    const auto* h = h_it == args->end() ? nullptr : std::get_if<int32_t>(&h_it->second);
    const auto* hz = hz_it == args->end() ? nullptr : std::get_if<int32_t>(&hz_it->second);
    if (!dev || !w || !h) {
      result->Error("display_arguments");
      return;
    }
    const bool ok = display_manager_.SetResolution(*dev, *w, *h, hz ? *hz : 60);
    result->Success(flutter::EncodableValue(ok));
  } else if (method == "restoreDisplays") {
    result->Success(flutter::EncodableValue(display_manager_.RestoreAll()));
  } else if (method == "hardwareTelemetry") {
    const auto snap = display_manager_.ReadHardwareTelemetry();
    result->Success(flutter::EncodableValue(flutter::EncodableMap{
        {flutter::EncodableValue("cpuPercent"), flutter::EncodableValue(snap.cpu_percent)},
        {flutter::EncodableValue("memoryUsedMb"), flutter::EncodableValue(snap.memory_used_mb)},
        {flutter::EncodableValue("memoryTotalMb"), flutter::EncodableValue(snap.memory_total_mb)},
        {flutter::EncodableValue("gpuName"), flutter::EncodableValue(snap.gpu_name)},
        {flutter::EncodableValue("uptimeSeconds"), flutter::EncodableValue(snap.uptime_seconds)},
    }));
  } else if (method == "wiredMacAddresses") {
    flutter::EncodableList list;
    for (const auto& item : ActiveWiredMacAddresses()) {
      list.emplace_back(flutter::EncodableMap{
          {flutter::EncodableValue("name"), flutter::EncodableValue(item.name)},
          {flutter::EncodableValue("mac"), flutter::EncodableValue(item.mac)},
      });
    }
    result->Success(flutter::EncodableValue(list));
  } else if (method == "sendSas") {
    result->Success(flutter::EncodableValue(DisplayManager::TriggerSendSas()));
  } else if (method == "listAudioOutputs") {
    flutter::EncodableList list;
    for (const auto& entry : DisplayManager::ListAudioOutputs()) {
      list.emplace_back(flutter::EncodableMap{
          {flutter::EncodableValue("id"), flutter::EncodableValue(entry.id)},
          {flutter::EncodableValue("name"), flutter::EncodableValue(entry.name)},
          {flutter::EncodableValue("isVirtual"),
           flutter::EncodableValue(entry.is_virtual)},
      });
    }
    result->Success(flutter::EncodableValue(list));
  } else if (method == "setCapsuleMode") {
    const auto* args = call.arguments()
        ? std::get_if<flutter::EncodableMap>(call.arguments())
        : nullptr;
    bool enable = false;
    bool compact = false;
    if (args) {
      const auto enabled_it = args->find(flutter::EncodableValue("enabled"));
      if (enabled_it != args->end()) {
        if (const auto* v = std::get_if<bool>(&enabled_it->second)) enable = *v;
      }
      const auto compact_it = args->find(flutter::EncodableValue("compact"));
      if (compact_it != args->end()) {
        if (const auto* v = std::get_if<bool>(&compact_it->second)) compact = *v;
      }
    }
    HWND hwnd = GetHandle();
    if (enable) {
      if (!capsule_mode_) {
        ::GetWindowRect(hwnd, &saved_capsule_rect_);
        capsule_mode_ = true;
      }
      RECT work{};
      ::SystemParametersInfoW(SPI_GETWORKAREA, 0, &work, 0);
      const UINT dpi = ::GetDpiForWindow(hwnd);
      const double scale = dpi > 0 ? static_cast<double>(dpi) / 96.0 : 1.0;
      const int bar_w = static_cast<int>((compact ? 240 : 660) * scale);
      const int bar_h = static_cast<int>(64 * scale);
      const int x = work.left + ((work.right - work.left) - bar_w) / 2;
      const int y = work.top + static_cast<int>(6 * scale);
      ::ShowWindow(hwnd, SW_SHOWNOACTIVATE);
      ::SetWindowPos(hwnd, HWND_TOPMOST, x, y, bar_w, bar_h,
                     SWP_NOACTIVATE | SWP_SHOWWINDOW);
    } else if (capsule_mode_) {
      capsule_mode_ = false;
      const int w = saved_capsule_rect_.right - saved_capsule_rect_.left;
      const int h = saved_capsule_rect_.bottom - saved_capsule_rect_.top;
      ::SetWindowPos(hwnd, HWND_NOTOPMOST, saved_capsule_rect_.left,
                     saved_capsule_rect_.top, w > 200 ? w : 1080,
                     h > 200 ? h : 720, SWP_SHOWWINDOW);
    }
    result->Success(flutter::EncodableValue(true));
  } else if (method == "wakeLanInterfaces") {
    flutter::EncodableList addresses;
    for (const auto& address : ActiveLanInterfaceAddresses()) {
      addresses.emplace_back(flutter::EncodableMap{
          {flutter::EncodableValue("address"), flutter::EncodableValue(address.address)},
          {flutter::EncodableValue("prefix"), flutter::EncodableValue(address.prefix_length)},
      });
    }
    result->Success(flutter::EncodableValue(addresses));
  } else if (method == "knownDesktop") {
    PWSTR path = nullptr;
    if (FAILED(SHGetKnownFolderPath(FOLDERID_Desktop, 0, nullptr, &path))) {
      CoTaskMemFree(path);
      result->Error("desktop_folder");
      return;
    }
    const auto location = Utf8FromUtf16(path);
    CoTaskMemFree(path);
    result->Success(flutter::EncodableValue(location));
  } else if (method == "pickPrivacyImage") {
    PrivacyImageFile image{};
    const auto picked = PickPrivacyImage(GetHandle(), &image);
    if (picked == PrivacyImagePick::kCancel) {
      result->Success();
    } else if (picked == PrivacyImagePick::kInvalid) {
      result->Error("privacy_image");
    } else {
      result->Success(flutter::EncodableValue(flutter::EncodableMap{
          {flutter::EncodableValue("path"),
           flutter::EncodableValue(Utf8FromUtf16(image.path.c_str()))},
          {flutter::EncodableValue("width"),
           flutter::EncodableValue(static_cast<int>(image.dimensions.cx))},
          {flutter::EncodableValue("height"),
           flutter::EncodableValue(static_cast<int>(image.dimensions.cy))},
      }));
    }
  } else if (method == "showPrivacyScreen") {
    const auto* args = call.arguments() ?
        std::get_if<flutter::EncodableMap>(call.arguments()) : nullptr;
    if (!args) {
      result->Error("privacy_arguments");
      return;
    }
    const auto live_entry = args->find(flutter::EncodableValue("live"));
    const auto* live_argument = live_entry == args->end() ? nullptr :
        std::get_if<bool>(&live_entry->second);
    const bool live = live_argument && *live_argument;
    if (SunshineStreaming() != std::optional<bool>(live)) {
      result->Error("privacy_streaming");
      return;
    }
    const auto mode_entry = args->find(flutter::EncodableValue("mode"));
    const auto* mode = mode_entry == args->end() ? nullptr :
        std::get_if<std::string>(&mode_entry->second);
    if (!mode || (*mode != "black" && *mode != "image")) {
      result->Error("privacy_mode");
      return;
    }
    const auto image_entry = args->find(flutter::EncodableValue("image"));
    const auto* image = image_entry == args->end() ? nullptr :
        std::get_if<std::string>(&image_entry->second);
    const auto id_entry = args->find(flutter::EncodableValue("id"));
    const auto* request_id = id_entry == args->end() ? nullptr :
        std::get_if<int32_t>(&id_entry->second);
    if (!request_id || *request_id <= 0) {
      result->Error("privacy_arguments");
      return;
    }
    const auto preview = privacy_screen_.Show(
        GetHandle(), *mode == "image", image ? Utf16FromUtf8(*image) : L"",
        live, *request_id);
    if (preview) {
      result->Success(flutter::EncodableValue(flutter::EncodableMap{
          {flutter::EncodableValue("imageFallback"),
           flutter::EncodableValue(preview->image_fallback)},
          {flutter::EncodableValue("hotkeyAvailable"),
           flutter::EncodableValue(preview->hotkey_available)},
      }));
    } else {
      result->Error("privacy_preview");
    }
  } else if (method == "renewPrivacyScreen") {
    if (privacy_screen_.Renew()) result->Success();
    else result->Error("privacy_lease");
  } else if (method == "hidePrivacyScreen") {
    privacy_screen_.Hide();
    result->Success();
  } else if (method == "notify") {
    auto icon = TrayIcon(GetHandle());
    icon.uFlags = NIF_INFO;
    icon.dwInfoFlags = NIIF_INFO;
    wcscpy_s(icon.szInfoTitle, L"\u5F3A\u54E5\u8FDC\u7A0B");
    wcscpy_s(icon.szInfo, L"\u6709\u8bbe\u5907\u6b63\u5728\u8bf7\u6c42\u8fde\u63a5");
    result->Success(flutter::EncodableValue(
        ::Shell_NotifyIconW(NIM_MODIFY, &icon) != FALSE));
  } else if (method == "show" || method == "showPrompt") {
    const bool was_hidden = !::IsWindowVisible(GetHandle()) || ::IsIconic(GetHandle());
    ShowApp();
    if (method == "showPrompt") {
      prompt_open_ = true;
      ::SetWindowPos(GetHandle(), HWND_TOPMOST, 0, 0, 0, 0,
                     SWP_NOMOVE | SWP_NOSIZE);
    }
    result->Success(flutter::EncodableValue(was_hidden));
  } else if (method == "finishPrompt") {
    const auto* hide = call.arguments() ? std::get_if<bool>(call.arguments()) : nullptr;
    prompt_open_ = false;
    ::SetWindowPos(GetHandle(), HWND_NOTOPMOST, 0, 0, 0, 0,
                   SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE);
    if (hide && *hide && tray_added_) ::ShowWindow(GetHandle(), SW_HIDE);
    result->Success();
  } else if (method == "readCredential") {
    PCREDENTIALW credential = nullptr;
    if (!::CredReadW(kCredentialName, CRED_TYPE_GENERIC, 0, &credential)) {
      if (::GetLastError() == ERROR_NOT_FOUND) result->Success();
      else result->Error("credential_read");
      return;
    }
    const std::string data(reinterpret_cast<const char*>(credential->CredentialBlob),
                           credential->CredentialBlobSize);
    ::CredFree(credential);
    result->Success(flutter::EncodableValue(data));
  } else if (method == "writeCredential") {
    const auto* data = call.arguments() ? std::get_if<std::string>(call.arguments()) : nullptr;
    if (!data || data->empty() || data->size() > CRED_MAX_CREDENTIAL_BLOB_SIZE) {
      result->Error("credential_size");
      return;
    }
    wchar_t target[] = L"LULU Remote/Sunshine host";
    CREDENTIALW credential{};
    credential.Type = CRED_TYPE_GENERIC;
    credential.TargetName = target;
    credential.CredentialBlob = reinterpret_cast<LPBYTE>(const_cast<char*>(data->data()));
    credential.CredentialBlobSize = static_cast<DWORD>(data->size());
    credential.Persist = CRED_PERSIST_LOCAL_MACHINE;
    if (!::CredWriteW(&credential, 0)) {
      result->Error("credential_write");
      return;
    }
    result->Success();
  } else {
    result->NotImplemented();
  }
}
