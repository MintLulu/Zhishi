import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/io_client.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:zhishi_student/api.dart';
import 'package:zhishi_student/main.dart';
import 'package:zhishi_student/recitation.dart';

const _draftsPath = '/api/v1/recitations/drafts';

class _LiveHttp extends HttpOverrides {}

class _FixtureClient extends IOClient {
  _FixtureClient() : super(_LiveHttp().createHttpClient(null));

  final requests = <Uri>[];

  @override
  Future<IOStreamedResponse> send(http.BaseRequest request) {
    requests.add(request.url);
    return super.send(request);
  }
}

void main() {
  final fixture = Platform.environment;
  final base = fixture['F3_DRAFT_API_BASE'];

  testWidgets(
    'opens older draft stages from the normal tab against the isolated API',
    (tester) async {
      String input(String name) => fixture['F3_DRAFT_$name']!;

      final endpoint = Uri.parse(base!);
      expect(endpoint.host, '127.0.0.1');
      expect(endpoint.path, '/api/v1');
      final classId = input('CLASS_ID');

      SharedPreferences.setMockInitialValues({});
      FlutterSecureStorage.setMockInitialValues({});
      final transport = _FixtureClient();
      addTearDown(transport.close);
      final api = Api(baseUrl: endpoint, client: transport);

      await tester.runAsync(() async {
        await tester.pumpWidget(ZhishiApp(api: api));
        final login = find.widgetWithText(FilledButton, '登录');
        await _waitFor(tester, login);
        final fields = find.byType(TextFormField);
        await tester.enterText(fields.at(0), input('ACCOUNT'));
        await tester.enterText(fields.at(1), input('PASSWORD'));
        await tester.tap(login);

        final tab = find.text('草稿');
        await _waitFor(tester, tab);
        await tester.tap(tab);

        final classFilter = find.byType(DropdownButton<String>);
        await _waitFor(tester, classFilter);
        if (tester.widget<DropdownButton<String>>(classFilter).value !=
            classId) {
          await tester.tap(classFilter);
          final className = find.text(input('CLASS_NAME')).last;
          await _waitFor(tester, className.hitTestable());
          await tester.tap(className.hitTestable());
          await tester.pump(const Duration(milliseconds: 350));
        }

        await _openDraft(tester, input('FIRST_TITLE'));
        await _waitFor(tester, _editor('独立复述', input('FIRST_BODY')));

        final draftPages = transport.requests
            .where((uri) =>
                uri.path == _draftsPath &&
                uri.queryParameters['classId'] == classId)
            .toList();
        final total = int.parse(input('TOTAL'));
        expect(total, greaterThan(100));
        expect(draftPages, hasLength((total + 99) ~/ 100));
        expect(draftPages.first.queryParameters, {'classId': classId});
        expect(
            draftPages
                .skip(1)
                .every((uri) => uri.queryParameters.containsKey('cursor')),
            isTrue);

        await tester.pageBack();
        await tester.pump(const Duration(milliseconds: 350));
        await _openDraft(tester, input('SUPPLEMENT_TITLE'));
        await _waitFor(tester, _editor('后续补充', input('SUPPLEMENT_TEXT')));
        expect(_body(input('SUPPLEMENT_BODY')), findsOneWidget);

        await tester.pageBack();
        await tester.pump(const Duration(milliseconds: 350));
        await _openDraft(tester, input('ASSESS_TITLE'));
        await _waitFor(tester, find.text('已自评 1 / 1 项'));
        expect(_body(input('ASSESS_BODY')), findsOneWidget);

        final details = transport.requests.map((uri) => uri.path);
        for (final stage in ['FIRST', 'SUPPLEMENT', 'ASSESS']) {
          expect(
              details, contains('/api/v1/recitations/${input('${stage}_ID')}'));
        }
        expect(details, isNot(contains('/api/v1/recitations')));
      });
    },
    skip: base == null,
  );
}

Future<void> _openDraft(WidgetTester tester, String title) async {
  final list = find.descendant(
    of: find.byType(DraftsSection),
    matching: find.byType(ListView),
  );
  await _waitFor(tester, list);
  final card = find.descendant(of: list, matching: find.text(title));
  final scrollable = find.descendant(of: list, matching: find.byType(Scrollable));
  await tester.scrollUntilVisible(
    card,
    350,
    scrollable: scrollable,
    maxScrolls: 40,
  );
  await _waitFor(tester, card.hitTestable());
  await tester.tap(card.hitTestable());
}

Finder _editor(String label, String text) => find.byWidgetPredicate(
      (widget) =>
          widget is TextField &&
          widget.decoration?.labelText == label &&
          widget.controller?.text == text,
      description: '$label editor with the saved value',
    );

Finder _body(String text) => find.byWidgetPredicate(
      (widget) => widget is SelectableText && widget.data == text,
      description: 'original saved body',
    );

Future<void> _waitFor(WidgetTester tester, Finder finder) async {
  // The test clock drives Flutter frames while real sockets finish in runAsync.
  final timer = Stopwatch()..start();
  do {
    await tester.pump(const Duration(milliseconds: 30));
    if (finder.evaluate().isNotEmpty) return;
    await Future<void>.delayed(const Duration(milliseconds: 30));
  } while (timer.elapsed < const Duration(seconds: 10));
  expect(finder, findsOneWidget);
}
