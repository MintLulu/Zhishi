import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/io_client.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:zhishi_student/api.dart';
import 'package:zhishi_student/learning_api.dart';
import 'package:zhishi_student/main.dart';
import 'package:zhishi_student/recitation.dart';

class _LiveHttp extends HttpOverrides {}

typedef _Request = ({String method, String path, Json? body});

class _LiveTransport extends http.BaseClient {
  _LiveTransport()
      : _zone = Zone.current,
        _io = IOClient(_LiveHttp().createHttpClient(null));

  final Zone _zone;
  final IOClient _io;
  final trace = <_Request>[];
  bool interruptSeal = false;
  int droppedSealReplies = 0;
  int blockedSealReads = 0;
  String? _blockSealRead;

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    final path = request.url.path;
    if (!path.contains('/auth/')) {
      final raw = (request as http.Request).body;
      trace.add((
        method: request.method,
        path: path,
        body: raw.isEmpty ? null : jsonDecode(raw) as Json
      ));
    }
    if (request.method == 'GET' && path == _blockSealRead) {
      _blockSealRead = null;
      blockedSealReads++;
      throw http.ClientException('Test kept the client offline for the first lookup', request.url);
    }
    // The widget test uses a fake clock. The actual socket lives in the real zone.
    final response = await _zone
        .run(() async => http.Response.fromStream(await _io.send(request)));
    if (interruptSeal && request.method == 'POST' &&
        path.endsWith('/seal-first') && response.statusCode == 200) {
      interruptSeal = false;
      droppedSealReplies++;
      _blockSealRead = path.substring(0, path.length - '/seal-first'.length);
      throw http.ClientException('Test dropped the successful seal response', request.url);
    }
    return http.StreamedResponse(
      Stream.value(response.bodyBytes),
      response.statusCode,
      headers: response.headers,
      request: request,
    );
  }

  @override
  void close() => _io.close();
}

Future<void> _visible(WidgetTester tester, Finder finder) async {
  final time = Stopwatch()..start();
  while (time.elapsed < const Duration(seconds: 8)) {
    await tester.pump(const Duration(milliseconds: 45));
    if (finder.evaluate().isNotEmpty) {
      await tester.pump(const Duration(milliseconds: 500));
      await tester.ensureVisible(finder);
      return;
    }
    await tester
        .runAsync(() => Future<void>.delayed(const Duration(milliseconds: 20)));
  }
  expect(finder, findsOneWidget);
}

Future<void> _tap(WidgetTester tester, Finder finder) async {
  await _visible(tester, finder);
  await tester.tap(finder);
  await tester.pump();
}

Future<void> _editIme(
  WidgetTester tester,
  Finder field, {
  required String before,
  required String after,
}) async {
  await _visible(tester, field);
  expect(tester.widget<TextField>(field).keyboardType, TextInputType.multiline);
  await tester.showKeyboard(field);
  tester.testTextInput.updateEditingValue(TextEditingValue(
    text: before,
    selection: TextSelection.collapsed(offset: before.length),
    composing: TextRange(start: before.length - 2, end: before.length),
  ));
  await tester.pump();
  tester.testTextInput.updateEditingValue(TextEditingValue(
    text: after,
    selection: TextSelection.collapsed(offset: after.length),
  ));
  await tester.pump();
}

Future<void> _choose(
    WidgetTester tester, KnowledgePoint point, Assessment result) async {
  await _tap(tester, find.byKey(ValueKey(point.id)));
  await _tap(tester, find.text(result.label).last);
  await tester.pumpAndSettle();
}

void main() {
  const endpoint = String.fromEnvironment('ZHISHI_TEST_API_URL');
  const joinCode = String.fromEnvironment('ZHISHI_TEST_JOIN_CODE');
  const interruptSeal = bool.fromEnvironment('ZHISHI_TEST_INTERRUPT_SEAL');
  final disabled = endpoint.isEmpty || joinCode.isEmpty;

  testWidgets(
      'live Flutter pages seal, restore, assess and review both corrected IME segments',
      (tester) async {
    SharedPreferences.setMockInitialValues({});
    FlutterSecureStorage.setMockInitialValues({});
    await tester.binding.setSurfaceSize(const Size(800, 1200));
    addTearDown(() => tester.binding.setSurfaceSize(null));

    final fixture = (await tester.runAsync(() async {
      final transport = _LiveTransport();
      addTearDown(transport.close);
      final api = Api(baseUrl: Uri.parse(endpoint), client: transport);
      final learning = LearningApi(api);
      final timestamp = DateTime.now().microsecondsSinceEpoch;
      final student = await api.signIn(
        account: 'flutter-ui-$timestamp',
        displayName: 'Flutter 页面验收',
        password: 'FixtureOnly-V3-Dart-27!',
      );
      final classroom = await learning.join(joinCode);
      final material = await learning.createMaterial(
        classId: classroom.id,
        title: '互斥锁实际页面 $timestamp',
        content: '互斥锁同一时刻只能由一个线程持有。一个线程持有另一个需要的锁，可能形成等待环。',
        visibility: MaterialVisibility.private,
        parseMode: ParseMode.manual,
      );
      final versionId = material.currentVersionId;
      await learning.savePoints(versionId, [
        const PointEdit(null, '互斥的含义'),
        const PointEdit(null, '循环等待的含义'),
      ]);
      await learning.saveKeywords(versionId, ['等待环']);
      final points = await learning.points(versionId);
      final legacy =
          await learning.createDraft(versionId, RecitationMode.challenge);
      await learning.saveDraft(legacy, '以前完成的练习。');
      await learning.saveAssessments(legacy.id, {
        for (final point in points) point.id: Assessment.unsure,
      });
      await learning.complete(legacy.id);
      return (
        transport: transport,
        api: api,
        learning: learning,
        student: student,
        classroom: classroom,
        material: material,
        points: points,
      );
    }))!;

    await tester.pumpWidget(MaterialApp(
        home: HomeScreen(
      student: fixture.student,
      learning: fixture.learning,
      signingOut: false,
      onSignOut: fixture.api.signOut,
    )));
    await _tap(tester, find.text('薄弱点'));
    await _visible(tester, find.text('互斥的含义'));
    expect(find.text('循环等待的含义'), findsOneWidget);
    await _tap(tester, find.text('材料'));
    await _tap(tester, find.text(fixture.material.title));

    fixture.transport.trace.clear();
    await _tap(tester, find.widgetWithText(FilledButton, '挑战复述'));
    final first = find.widgetWithText(TextField, '独立复述');
    await _visible(tester, first);
    expect(
        fixture.transport.trace.where((request) =>
            request.path.endsWith('/challenge-keywords') ||
            request.path.endsWith('/preassessment') ||
            request.path.endsWith('/my-keywords')),
        isEmpty);
    final created = fixture.transport.trace.singleWhere((request) =>
        request.method == 'POST' && request.path.endsWith('/recitations'));
    expect(created.body?['flow'], 'F3_V02');
    final id = created.body!['id'] as String;
    final draftPath = '/api/v1/recitations/$id';

    const firstText = '互斥锁同一时刻只能由一个线程持有。';
    await _editIme(tester, first,
        before: '互斥锁同一时刻只能由一个线程吃有。', after: firstText);
    fixture.transport.interruptSeal = interruptSeal;
    await _tap(tester, find.text('完成首轮，看提示'));
    if (interruptSeal) {
      await _visible(tester, find.textContaining('暂时无法确认'));
      expect(fixture.transport.droppedSealReplies, 1);
      expect(fixture.transport.blockedSealReads, 1);
      expect(tester.widget<TextField>(first).controller!.text, firstText);
      expect(find.text('等待环'), findsNothing);
      await _tap(tester, find.text('核对封存状态'));
    }
    await _visible(tester, find.text('等待环'));
    expect(find.text(firstText), findsOneWidget);
    expect(find.widgetWithText(TextField, '独立复述'), findsNothing);
    final stageTrace = fixture.transport.trace
        .where((request) => request.path.startsWith(draftPath))
        .toList();
    final seal = stageTrace
        .indexWhere((request) => request.path.endsWith('/seal-first'));
    final keywords = stageTrace
        .indexWhere((request) => request.path.endsWith('/challenge-keywords'));
    expect(seal, greaterThanOrEqualTo(0));
    expect(keywords, greaterThan(seal));
    expect(stageTrace[seal].body?['body'], firstText);
    if (interruptSeal) {
      expect(stageTrace.where((r) => r.path.endsWith('/seal-first')), hasLength(1));
      expect(stageTrace.where((r) => r.path.endsWith('/challenge-keywords')), hasLength(1));
      expect(stageTrace[seal + 1].method, 'GET');
      expect(stageTrace[seal + 1].path, draftPath);
      expect(stageTrace[seal + 2].method, 'GET');
      expect(stageTrace[seal + 2].path, draftPath);
      expect(keywords, seal + 3);
      final stored = (await tester.runAsync(() => fixture.learning.recitation(id)))!;
      expect(stored.isSupplement, isTrue);
      expect(stored.revision, (stageTrace[seal].body?['revision'] as int) + 1);
      expect(stored.body, firstText);
    }

    await tester.enterText(find.widgetWithText(TextField, '后续补充'), '两个线程互相等代。');
    await tester.pump();
    await _tap(tester, find.text('保存草稿'));
    await _visible(tester, find.text('草稿已保存'));
    await tester.pageBack();
    await tester.pumpAndSettle();
    await tester.pageBack();
    await _tap(tester, find.text('草稿'));
    await _tap(tester, find.text(fixture.material.title));
    final supplement = find.widgetWithText(TextField, '后续补充');
    await _visible(tester, supplement);
    expect(find.text('两个线程互相等代。'), findsOneWidget);
    expect(find.text(firstText), findsOneWidget);

    const supplementText = '两个线程互相等待对方先释放锁。';
    await _editIme(tester, supplement,
        before: '两个线程互相等待对方先释放所。', after: supplementText);
    await _tap(tester, find.text('进入自评'));
    await _visible(tester, find.text('已自评 0 / 2 项'));
    await _visible(tester, find.textContaining('可继续手选'));
    expect(find.text(firstText), findsOneWidget);
    expect(find.text(supplementText), findsOneWidget);

    final updates = fixture.transport.trace
        .where(
            (request) => request.path == draftPath && request.method == 'PATCH')
        .toList();
    expect(updates.last.body?['supplementBody'], supplementText);
    expect(updates.last.body?['flow'], 'F3_V02');
    final evaluate = fixture.transport.trace
        .singleWhere((request) => request.path == '$draftPath/evaluate');
    expect(evaluate.body?['revision'],
        (updates.last.body?['revision'] as int) + 1);
    expect(fixture.transport.trace.indexOf(evaluate),
        greaterThan(fixture.transport.trace.indexOf(updates.last)));

    await _choose(tester, fixture.points.first, Assessment.mastered);
    await _tap(tester, find.text('保存自评'));
    await _visible(tester, find.text('自评已保存'));
    final weakBefore = (await tester
        .runAsync(() => fixture.learning.weakPoints(1, fixture.classroom.id)))!;
    expect(weakBefore.items, hasLength(2));

    await _choose(tester, fixture.points.last, Assessment.missed);
    await _tap(tester, find.text('确认全部并完成'));
    await _visible(tester, find.text('复述已完成'));
    final submits = fixture.transport.trace
        .where((request) =>
            request.path == '$draftPath/assessments' && request.method == 'PUT')
        .toList();
    final complete = fixture.transport.trace
        .singleWhere((request) => request.path == '$draftPath/complete');
    expect(submits, hasLength(2));
    expect(complete.body?['revision'],
        (submits.last.body?['revision'] as int) + 1);
    expect(fixture.transport.trace.indexOf(complete),
        greaterThan(fixture.transport.trace.indexOf(submits.last)));

    await tester.pageBack();
    await _tap(tester, find.text('薄弱点'));
    await _visible(tester, find.text('循环等待的含义'));
    expect(find.text('互斥的含义'), findsNothing);
    await _tap(tester, find.text('查看上次复述'));
    await _visible(tester, find.text('复述已完成'));
    expect(find.byType(RecitationPage), findsOneWidget);
    expect(find.text('独立复述'), findsOneWidget);
    expect(find.text('后续补充'), findsOneWidget);
    expect(find.text(firstText), findsOneWidget);
    expect(find.text(supplementText), findsOneWidget);

    await tester.runAsync(fixture.api.signOut);
  }, skip: disabled);
}
