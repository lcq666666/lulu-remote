import 'dart:io';

/// A remote Windows PC (a Sunshine host).
///
/// Only non-secret fields are stored here. The Sunshine admin password,
/// the LULU client certificate/key and the pinned server certificate live
/// in [SecureStore] (flutter_secure_storage), never in this object and
/// never in SharedPreferences.
class Device {
  Device({
    required this.id,
    required this.name,
    required this.meshAddress,
    this.network = NetworkKind.tailscale,
    this.sunshinePort = 47989,
    this.webPort = 47990,
    this.appName = 'Desktop',
    this.appId,
    this.hostUuid,
    this.paired = false,
    this.lastSeen,
    this.wakeMac,
    this.wakeRelayAddress,
    this.group = '',
    this.nickname = '',
    this.alternateAddresses = const [],
    this.autoUnlockEnabled = false,
    this.favorite = false,
    this.lastConnectedAt,
  });

  factory Device.fromJson(Map<String, dynamic> json) => Device(
        id: json['id'] as String,
        name: json['name'] as String,
        meshAddress: json['meshAddress'] as String,
        network: NetworkKind.values.firstWhere(
          (e) => e.name == (json['network'] as String? ?? 'tailscale'),
          orElse: () => NetworkKind.tailscale,
        ),
        sunshinePort: json['sunshinePort'] as int? ?? 47989,
        webPort: json['webPort'] as int? ?? 47990,
        appName: json['appName'] as String? ?? 'Desktop',
        appId: json['appId'] as int?,
        hostUuid: json['hostUuid'] as String?,
        paired: json['paired'] as bool? ?? false,
        wakeMac: json['wakeMac'] as String?,
        wakeRelayAddress: json['wakeRelayAddress'] as String?,
        group: (json['group'] as String? ?? '').trim(),
        nickname: (json['nickname'] as String? ?? '').trim(),
        alternateAddresses: [
          for (final item in (json['alternateAddresses'] as List? ?? const []))
            if (item is String && item.trim().isNotEmpty) item.trim(),
        ],
        autoUnlockEnabled: json['autoUnlockEnabled'] as bool? ?? false,
        favorite: json['favorite'] as bool? ?? false,
        lastConnectedAt: json['lastConnectedAt'] == null
            ? null
            : DateTime.tryParse(json['lastConnectedAt'] as String),
        lastSeen: json['lastSeen'] == null
            ? null
            : DateTime.tryParse(json['lastSeen'] as String),
      );

  final String id;
  String name;
  String meshAddress;
  NetworkKind network;

  /// NVHTTP plaintext port. Sunshine derives every port from this base
  /// (default 47989): /serverinfo and /pair live here; TLS is base-5
  /// (47984) and is read from /serverinfo's HttpsPort, never assumed.
  int sunshinePort;

  /// Sunshine web UI / API port (base+1, default 47990).
  int webPort;

  /// App to stream, by name for moonlight-qt (`stream <host> "Desktop"`).
  String appName;

  /// Numeric app id from /applist, when available after in-app pairing.
  int? appId;

  /// Host UUID recorded during in-app pairing, when available.
  String? hostUuid;

  final String? wakeMac;
  final String? wakeRelayAddress;
  final String group;
  final String nickname;

  /// Optional extra private addresses (e.g. LAN + Tailscale + ZeroTier +
  /// NatPierce) probed automatically so the fastest reachable route wins.
  final List<String> alternateAddresses;

  /// Non-secret preference: whether to attempt a single automatic lock-screen
  /// unlock using the encrypted credential in [SecureStore] when connecting.
  final bool autoUnlockEnabled;

  /// Non-secret UI preference: pinned in Quick Connect favorites.
  final bool favorite;

  /// Non-secret timestamp of the most recent remote session.
  final DateTime? lastConnectedAt;

  String get displayName => nickname.isEmpty ? name : nickname;

  /// Deduplicated candidate addresses ordered with primary first.
  List<String> get candidateAddresses {
    final seen = <String>{};
    final result = <String>[];
    for (final raw in [meshAddress, ...alternateAddresses]) {
      final trimmed = raw.trim();
      if (trimmed.isNotEmpty && seen.add(trimmed)) {
        result.add(trimmed);
      }
    }
    return result;
  }

  bool paired;
  DateTime? lastSeen;

  /// Plaintext NVHTTP base URL, e.g. http://100.64.0.5:47989
  String get nvhttpBase => 'http://$meshAddress:$sunshinePort';

  /// Sunshine web UI base URL, e.g. https://100.64.0.5:47990
  String get webBase => 'https://$meshAddress:$webPort';

  /// TLS NVHTTP base URL. The port is a fallback only; PairingService
  /// replaces it with the HttpsPort read from /serverinfo when known.
  String get tlsBase => 'https://$meshAddress:${sunshinePort - 5}';

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'meshAddress': meshAddress,
        'network': network.name,
        'sunshinePort': sunshinePort,
        'webPort': webPort,
        'appName': appName,
        'appId': appId,
        'hostUuid': hostUuid,
        'paired': paired,
        if (wakeMac != null) 'wakeMac': wakeMac,
        if (wakeRelayAddress != null) 'wakeRelayAddress': wakeRelayAddress,
        if (group.isNotEmpty) 'group': group,
        if (nickname.isNotEmpty) 'nickname': nickname,
        if (alternateAddresses.isNotEmpty)
          'alternateAddresses': alternateAddresses,
        if (autoUnlockEnabled) 'autoUnlockEnabled': true,
        if (favorite) 'favorite': true,
        if (lastConnectedAt != null)
          'lastConnectedAt': lastConnectedAt!.toIso8601String(),
        'lastSeen': lastSeen?.toIso8601String(),
      };

  Device copyWith({
    bool? paired,
    int? appId,
    String? hostUuid,
    String? meshAddress,
    NetworkKind? network,
    List<String>? alternateAddresses,
    bool? autoUnlockEnabled,
    bool? favorite,
    DateTime? lastConnectedAt,
    String? wakeMac,
  }) =>
      Device(
        id: id,
        name: name,
        meshAddress: meshAddress ?? this.meshAddress,
        network: network ?? this.network,
        sunshinePort: sunshinePort,
        webPort: webPort,
        appName: appName,
        appId: appId ?? this.appId,
        hostUuid: hostUuid ?? this.hostUuid,
        paired: paired ?? this.paired,
        lastSeen: lastSeen,
        wakeMac: wakeMac ?? this.wakeMac,
        wakeRelayAddress: wakeRelayAddress,
        group: group,
        nickname: nickname,
        alternateAddresses: alternateAddresses ?? this.alternateAddresses,
        autoUnlockEnabled: autoUnlockEnabled ?? this.autoUnlockEnabled,
        favorite: favorite ?? this.favorite,
        lastConnectedAt: lastConnectedAt ?? this.lastConnectedAt,
      );
}

/// Groups saved devices without filtering inactive ones or changing list order.
Map<String, List<Device>> groupDevices(Iterable<Device> devices) {
  final groups = <String, List<Device>>{};
  for (final device in devices) {
    (groups[device.group] ??= []).add(device);
  }
  return groups;
}

enum NetworkKind {
  lan,
  easytier,
  tailscale,
  zerotier,
  natpierce;

  static NetworkKind? detect(String host) {
    final ip = InternetAddress.tryParse(host);
    if (ip == null || ip.type != InternetAddressType.IPv4) return null;
    final bytes = ip.rawAddress;
    if (bytes[0] == 192 && bytes[1] == 168) return lan;
    if (bytes[0] == 172 && bytes[1] >= 16 && bytes[1] <= 31) return lan;
    if (bytes[0] == 10 && bytes[1] == 126) return easytier;
    if (bytes[0] == 10) return natpierce;
    if (bytes[0] == 100 && bytes[1] >= 64 && bytes[1] <= 127) return tailscale;
    return null;
  }
}

extension NetworkKindLabel on NetworkKind {
  String get label => switch (this) {
        NetworkKind.lan => '局域网',
        NetworkKind.easytier => 'EasyTier 极速直连',
        NetworkKind.tailscale => 'Tailscale',
        NetworkKind.zerotier => 'ZeroTier',
        NetworkKind.natpierce => '皎月连',
      };
}
