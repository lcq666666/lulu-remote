// SPDX-License-Identifier: GPL-3.0-only

import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/pairing_in_process.dart';

Map<String, dynamic> decode(String line) =>
    jsonDecode(line) as Map<String, dynamic>;

void main() {
  test('answers a ping inside the launcher process and closes the stream',
      () async {
    final replies = await exchangeInProcess(
      jsonEncode({'version': 1, 'operation': 'ping'}),
    ).toList();

    expect(replies, hasLength(1));
    expect(decode(replies.single), {'version': 1, 'event': 'result'});
  });

  test('turns a malformed request into one error event', () async {
    final replies = await exchangeInProcess('not json').toList();

    expect(replies, hasLength(1));
    final decoded = decode(replies.single);
    expect(decoded['version'], 1);
    expect(decoded['event'], 'error');
    expect(decoded['message'], isA<String>());
    expect(decoded['message'], isNotEmpty);
  });

  test('rejects an unknown protocol version without touching the network',
      () async {
    final replies = await exchangeInProcess(
      jsonEncode({'version': 2, 'operation': 'ping'}),
    ).toList();

    expect(replies.single, contains('"event":"error"'));
  });

  test('each exchange gets its own stream and sees only its own replies',
      () async {
    final first = exchangeInProcess(
      jsonEncode({'version': 1, 'operation': 'ping'}),
    );
    final second = exchangeInProcess('garbage');

    final results = await Future.wait([first.toList(), second.toList()]);

    expect(results[0].single, contains('"event":"result"'));
    expect(results[1].single, contains('"event":"error"'));
  });
}
