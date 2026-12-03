import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:zhishi_student/api.dart';
import 'package:zhishi_student/learning_api.dart';
import 'package:zhishi_student/materials.dart';
import 'package:zhishi_student/recitation.dart';

import 'recitation_test.dart' show envelope;

const _detail = '/api/v1/recitations/draft';

Map<String, Object> _record({
  String mode = 'CHALLENGE',
  String stage = 'DRAFT',
  int revision = 1,
  String body = '',
  String supplement = '',
}) =>
    {
      'id': 'draft',
      'versionId': 'version',
      'mode': mode,
      'state': stage == 'COMPLETE' ? 'COMPLETED' : 'DRAFT',
      'stage': stage,
      'flow': 'F3_V02',
      'revision': revision,
      'body': body,
      'supplementBody': supplement,
    };

Future<void> _open(
  WidgetTester tester,
  Future<http.Response> Function(http.Request) dispatch,
) async {
  await tester.binding.setSurfaceSize(const Size(800, 1200));
  addTearDown(() => tester.binding.setSurfaceSize(null));
  await tester.pumpWidget(MaterialApp(
      home: RecitationPage(
    learning: LearningApi(Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient(dispatch),
    )),
    recitationId: 'draft',
  )));
  await tester.pumpAndSettle();
}

Future<void> _tap(WidgetTester tester, String label) async {
  final button = find.text(label);
  await tester.ensureVisible(button);
  await tester.tap(button);
  await tester.pumpAndSettle();
}

Map<String, Object> _point(String id, String text) => {
      'id': id,
      'pointText': text,
      'origin': 'MANUAL',
    };

Map<String, Object> _selected(String id, String result) => {
      'knowledgePointId': id,
      'result': result,
    };

Map<String, Object> _suggestion(
  String id,
  String result,
  String reason, {
  String source = 'INDEPENDENT',
  String quote = '互斥',
}) =>
    {
      ..._selected(id, result),
      'reason': reason,
      'source': source,
      'quote': quote
    };

const _pointsPath = '/api/v1/material-versions/version/knowledge-points';
const _assessments = '$_detail/assessments';
const _preassessment = '$_detail/preassessment';
const _chat = '$_detail/assessment-chat';
const _complete = '$_detail/complete';

Finder _choice(String id) => find.byKey(ValueKey(id));

Assessment? _selection(WidgetTester tester, String id) => tester
    .widget<DropdownButtonFormField<Assessment>>(_choice(id))
    .initialValue;

Future<void> _choose(WidgetTester tester, String id, Assessment result) async {
  await tester.ensureVisible(_choice(id));
  await tester.tap(_choice(id));
  await tester.pumpAndSettle();
  await tester.tap(find.text(result.label).last);
  await tester.pumpAndSettle();
}

Future<void> _sendChat(WidgetTester tester, String message) async {
  final editor = find.widgetWithText(TextField, '给 AI 的文字');
  await tester.ensureVisible(editor);
  await tester.enterText(editor, message);
  await _tap(tester, '发送');
}

void main() {
  testWidgets('seals the final keyboard text before fetching private keywords',
      (tester) async {
    final seal = Completer<http.Response>();
    final requests = <String>[];
    await _open(tester, (request) async {
      requests.add(request.url.path);
      switch (request.url.path) {
        case _detail:
          return envelope(_record());
        case '$_detail/seal-first':
          expect(jsonDecode(request.body), {
            'revision': 1,
            'body': '互斥锁只能由一个线程持有。',
            'skipFirst': false,
          });
          return seal.future;
        case '$_detail/challenge-keywords':
          return envelope({
            'terms': ['等待环']
          });
        default:
          fail('Unexpected request: $request');
      }
    });

    expect(requests, [_detail]);
    expect(find.text('等待环'), findsNothing);
    final editor = find.byType(TextField);
    expect(
        tester.widget<TextField>(editor).keyboardType, TextInputType.multiline);
    await tester.showKeyboard(editor);
    tester.testTextInput.updateEditingValue(const TextEditingValue(
      text: '互斥所只能由一个线程持有。',
      composing: TextRange(start: 2, end: 3),
    ));
    tester.testTextInput
        .updateEditingValue(const TextEditingValue(text: '互斥锁只能由一个线程持有。'));
    await tester.pump();
    await tester.tap(find.text('完成首轮，看提示'));
    await tester.pump();

    expect(requests, [_detail, '$_detail/seal-first']);
    expect(find.text('等待环'), findsNothing);
    seal.complete(envelope(_record(
      stage: 'SUPPLEMENT',
      revision: 2,
      body: '互斥锁只能由一个线程持有。',
    )));
    await tester.pumpAndSettle();

    expect(requests,
        [_detail, '$_detail/seal-first', '$_detail/challenge-keywords']);
    expect(
        find.byWidgetPredicate(
            (w) => w is SelectableText && w.data == '互斥锁只能由一个线程持有。'),
        findsOneWidget);
    expect(find.text('等待环'), findsOneWidget);
    expect(find.widgetWithText(TextField, '后续补充'), findsOneWidget);
  });

  for (final skipFirst in [false, true]) {
    testWidgets('recovers a lost seal reply from matching detail (skip: $skipFirst)',
        (tester) async {
      const first = '互斥锁同一时刻只能由一个线程持有。';
      final requests = <String>[];
      var submitted = false;
      await _open(tester, (request) async {
        final path = request.url.path;
        requests.add(path);
        switch (path) {
          case _detail:
            if (!submitted) return envelope(_record());
            return envelope(_record(
              stage: 'SUPPLEMENT',
              revision: 3,
              body: skipFirst ? '' : first,
              supplement: '已从另一端补充。',
            ));
          case '$_detail/seal-first':
            expect(jsonDecode(request.body), {
              'revision': 1,
              'body': skipFirst ? '' : '  $first  ',
              'skipFirst': skipFirst,
            });
            submitted = true;
            if (skipFirst) throw TimeoutException('response lost');
            throw http.ClientException('response lost');
          case '$_detail/challenge-keywords':
            return envelope({'terms': ['等待环']});
          default:
            fail('Unexpected request: $request');
        }
      });

      if (!skipFirst) {
        await tester.enterText(find.byType(TextField), '  $first  ');
        await tester.pump();
      }
      await _tap(tester, skipFirst ? '暂时想不起来，看提示' : '完成首轮，看提示');
      expect(find.widgetWithText(TextField, '独立复述'), findsNothing);
      final supplement = find.widgetWithText(TextField, '后续补充');
      expect(tester.widget<TextField>(supplement).controller!.text, '已从另一端补充。');
      if (!skipFirst) expect(find.text(first), findsOneWidget);
      expect(find.text('等待环'), findsOneWidget);
      expect(requests, [_detail, '$_detail/seal-first', _detail, '$_detail/challenge-keywords']);
    });
  }

  for (final readback in ['DRAFT', 'OFFLINE', 'UNKNOWN', 'MISMATCH', 'ASSESS']) {
    testWidgets('a lost seal reply preserves local input on $readback',
        (tester) async {
      const local = '\u00a0互斥锁保护共享资源。';
      final requests = <String>[];
      var submitted = false;
      await _open(tester, (request) async {
        final path = request.url.path;
        requests.add(path);
        if (path == '$_detail/seal-first') {
          submitted = true;
          throw http.ClientException('response lost');
        }
        if (readback == 'ASSESS') {
          if (path == _pointsPath) return envelope({'items': [_point('p1', '互斥')]});
          if (path == _assessments || path == _preassessment) {
            return envelope({'revision': 2, 'items': [], 'available': false});
          }
        }
        expect(path, _detail);
        if (!submitted || readback == 'DRAFT') return envelope(_record());
        if (readback == 'OFFLINE') throw http.ClientException('still offline');
        return envelope(_record(
          stage: readback == 'MISMATCH' ? 'SUPPLEMENT' : readback,
          revision: 2,
          body: readback == 'ASSESS' ? local : '互斥锁保护共享资源。',
        ));
      });

      await tester.enterText(find.byType(TextField), local);
      await tester.pump();
      await _tap(tester, '完成首轮，看提示');
      final editor = find.widgetWithText(TextField, '独立复述');
      expect(tester.widget<TextField>(editor).controller!.text, local);
      expect(find.widgetWithText(TextField, '后续补充'), findsNothing);
      expect(requests, [_detail, '$_detail/seal-first', _detail]);
      if (readback == 'MISMATCH' || readback == 'ASSESS') {
        expect(find.text('重新加载服务器草稿'), findsOneWidget);
        if (readback == 'ASSESS') {
          await _tap(tester, '重新加载服务器草稿');
          await _tap(tester, '重新加载');
          expect(find.text('已自评 0 / 1 项'), findsOneWidget);
          expect(editor, findsNothing);
          expect(requests.where((path) => path.endsWith('/seal-first')), hasLength(1));
          expect(requests.where((path) => path.endsWith('/challenge-keywords')), isEmpty);
        }
      } else {
        expect(
          find.textContaining(readback == 'DRAFT' ? '尚未封存' : '暂时无法确认'),
          findsOneWidget,
        );
        expect(find.text('重新加载服务器草稿'), findsNothing);
      }
    });
  }

  for (final reopened in ['SUPPLEMENT', 'DRAFT', 'EDITED', 'DRAFT_EDITED']) {
    testWidgets('an unconfirmed seal checks rather than rewriting on reconnect ($reopened)',
        (tester) async {
      const first = '首轮原文。';
      const newerText = '首轮原文。联网前新加的话。';
      final stillDraft = reopened == 'DRAFT' || reopened == 'DRAFT_EDITED';
      final latest = reopened == 'DRAFT_EDITED' ? newerText : first;
      final requests = <String>[];
      var posts = 0;
      var online = true;
      await _open(tester, (request) async {
        final path = request.url.path;
        requests.add(path);
        switch (path) {
          case _detail:
            if (!online) throw http.ClientException('offline read');
            if (posts == 0 || stillDraft) return envelope(_record());
            return envelope(_record(stage: 'SUPPLEMENT', revision: 2, body: first));
          case '$_detail/seal-first':
            posts++;
            if (posts == 1) {
              online = false;
              throw http.ClientException('offline after seal');
            }
            expect(stillDraft, isTrue);
            expect(jsonDecode(request.body), {
              'body': latest, 'revision': 1, 'skipFirst': false,
            });
            return envelope(_record(stage: 'SUPPLEMENT', revision: 2, body: latest));
          case '$_detail/challenge-keywords':
            return envelope({'terms': ['等待环']});
          default:
            fail('Unexpected request: $request');
        }
      });

      final editor = find.widgetWithText(TextField, '独立复述');
      await tester.enterText(editor, first);
      await tester.pump();
      await _tap(tester, '完成首轮，看提示');
      expect(requests, [_detail, '$_detail/seal-first', _detail]);
      expect(find.textContaining('暂时无法确认'), findsOneWidget);
      expect(tester.widget<TextField>(editor).controller!.text, first);
      expect(tester.widget<FilledButton>(
        find.widgetWithText(FilledButton, '完成首轮，看提示'),
      ).onPressed, isNull);
      expect(tester.widget<OutlinedButton>(
        find.widgetWithText(OutlinedButton, '保存草稿'),
      ).onPressed, isNull);

      final scope = find.ancestor(
        of: editor,
        matching: find.byWidgetPredicate((widget) => widget is PopScope),
      ).first;
      tester.widget<PopScope>(scope).onPopInvokedWithResult!(false, null);
      await tester.pumpAndSettle();
      expect(find.text('离开复述'), findsOneWidget);
      expect(tester.widget<FilledButton>(
        find.widgetWithText(FilledButton, '保存并离开'),
      ).onPressed, isNull);
      await _tap(tester, '继续编辑');

      await _tap(tester, '核对封存状态');
      expect(posts, 1);
      expect(requests.last, _detail);
      expect(find.textContaining('暂时无法确认'), findsOneWidget);
      if (reopened == 'EDITED' || reopened == 'DRAFT_EDITED') {
        await tester.enterText(editor, newerText);
        await tester.pump();
        if (reopened == 'EDITED') {
          await tester.enterText(editor, first);
          await tester.pump();
        }
      }

      online = true;
      await _tap(tester, '核对封存状态');
      expect(posts, 1);
      if (stillDraft) {
        expect(requests.where((p) => p.endsWith('/challenge-keywords')), isEmpty);
        expect(tester.widget<TextField>(editor).controller!.text, latest);
        expect(find.text('重新加载服务器草稿'), findsNothing);
        expect(tester.widget<OutlinedButton>(
          find.widgetWithText(OutlinedButton, '保存草稿'),
        ).onPressed, isNotNull);
        expect(find.textContaining('尚未封存'), findsOneWidget);
        expect(find.text('核对封存状态'), findsNothing);
        await _tap(tester, '完成首轮，看提示');
        expect(posts, 2);
      } else if (reopened == 'EDITED') {
        expect(requests.where((p) => p.endsWith('/challenge-keywords')), isEmpty);
        expect(tester.widget<TextField>(editor).controller!.text, first);
        expect(find.text('重新加载服务器草稿'), findsOneWidget);
        return;
      }
      expect(find.widgetWithText(TextField, '后续补充'), findsOneWidget);
      expect(find.text('等待环'), findsOneWidget);
      expect(requests.where((p) => p.endsWith('/challenge-keywords')), hasLength(1));
    });
  }

  for (final status in [404, 409, 500]) {
    testWidgets(
        'seal failure $status retains independent text and reveals nothing',
        (tester) async {
      final requests = <String>[];
      await _open(tester, (request) async {
        requests.add(request.url.path);
        if (request.url.path == '$_detail/seal-first') {
          return envelope(
              {}, status, status == 409 ? 'REVISION_CONFLICT' : 'ERROR');
        }
        return envelope(_record(body: '之前保存'));
      });

      await tester.enterText(find.byType(TextField), '没保存的改动');
      await _tap(tester, '完成首轮，看提示');
      expect(find.text('没保存的改动'), findsOneWidget);
      expect(find.text('后续补充'), findsNothing);
      expect(requests, [_detail, '$_detail/seal-first']);
      if (status == 409) {
        await tester.tap(find.text('重新加载服务器草稿'));
        await tester.pumpAndSettle();
        await _tap(tester, '取消');
        expect(find.text('没保存的改动'), findsOneWidget);
        expect(requests, [_detail, '$_detail/seal-first']);
      }
    });
  }

  testWidgets(
      'empty first round takes an explicit skip and empty supplement cannot evaluate',
      (tester) async {
    final requests = <String>[];
    await _open(tester, (request) async {
      requests.add(request.url.path);
      if (request.url.path == '$_detail/seal-first') {
        expect(jsonDecode(request.body),
            {'revision': 1, 'body': '', 'skipFirst': true});
        return envelope(_record(stage: 'SUPPLEMENT', revision: 2));
      }
      if (request.url.path == '$_detail/challenge-keywords') {
        return envelope({'terms': []});
      }
      return envelope(_record());
    });

    await tester.enterText(find.byType(TextField), '记得一点');
    await tester.pump();
    expect(
        tester
            .widget<OutlinedButton>(
                find.widgetWithText(OutlinedButton, '暂时想不起来，看提示'))
            .onPressed,
        isNull);
    await tester.enterText(find.byType(TextField), '');
    await tester.pump();
    await _tap(tester, '暂时想不起来，看提示');
    expect(find.text('此版本还没有个人关键词。'), findsOneWidget);
    await _tap(tester, '进入自评');
    expect(find.text('请至少填写一段复述。'), findsOneWidget);
    expect(requests,
        [_detail, '$_detail/seal-first', '$_detail/challenge-keywords']);
  });

  for (final saveFailed in [true, false]) {
    testWidgets(
        'supplement saves a final edit before evaluate (save fails: $saveFailed)',
        (tester) async {
      var termRequests = 0;
      final mutations = <String>[];
      await _open(tester, (request) async {
        switch (request.url.path) {
          case _detail:
            if (request.method == 'PATCH') {
              mutations.add('PATCH');
              expect(jsonDecode(request.body), {
                'flow': 'F3_V02',
                'revision': 2,
                'supplementBody': 'A 和 B 互相等待锁。',
              });
              if (saveFailed) return envelope({}, 500, 'SAVE_FAILED');
              return envelope(_record(
                  stage: 'SUPPLEMENT',
                  revision: 3,
                  supplement: 'A 和 B 互相等待锁。'));
            }
            return envelope(_record(
                stage: 'SUPPLEMENT', revision: 2, supplement: 'A 和 B 等带。'));
          case '$_detail/challenge-keywords':
            termRequests++;
            return termRequests == 1
                ? envelope({}, 500, 'KEYWORDS_FAILED')
                : envelope({
                    'terms': ['等待环']
                  });
          case '$_detail/evaluate':
            mutations.add('EVALUATE');
            expect(jsonDecode(request.body), {'flow': 'F3_V02', 'revision': 3});
            return envelope(_record(
                stage: 'ASSESS', revision: 4, supplement: 'A 和 B 互相等待锁。'));
          case '/api/v1/material-versions/version/knowledge-points':
            return envelope({'items': []});
          case '$_detail/assessments':
            return envelope({'items': [], 'revision': 4});
          case '$_detail/preassessment':
            return envelope({'available': false, 'revision': 4, 'items': []});
          default:
            fail('Unexpected request: $request');
        }
      });

      expect(find.text('独立复述'), findsOneWidget);
      expect(find.text('A 和 B 等带。'), findsOneWidget);
      expect(termRequests, 1);
      await _tap(tester, '重试加载关键词');
      expect(find.text('等待环'), findsOneWidget);
      await tester.enterText(find.byType(TextField), 'A 和 B 互相等待锁。');
      await tester.tap(find.text('进入自评'));
      await tester.pumpAndSettle();
      expect(mutations, saveFailed ? ['PATCH'] : ['PATCH', 'EVALUATE']);
      if (saveFailed) {
        expect(find.widgetWithText(TextField, 'A 和 B 互相等待锁。'), findsOneWidget);
      } else {
        expect(find.widgetWithText(TextField, '后续补充'), findsNothing);
      }
    });
  }

  for (final mode in ['HINT', 'CHALLENGE']) {
    testWidgets(
        'material opens $mode using the enhanced flow and a stable retry id',
        (tester) async {
      final creates = <Json>[];
      final version = {
        'id': 'version',
        'versionNo': 1,
        'title': '材料一',
        'parseStatus': 'READY'
      };
      final learning = LearningApi(Api(
        baseUrl: Uri.parse('https://student.example/api/v1'),
        client: MockClient((request) async {
          switch (request.url.path) {
            case '/api/v1/materials/material':
              return envelope({
                'id': 'material',
                'classId': 'class',
                'title': '材料一',
                'currentVersionId': 'version',
              });
            case '/api/v1/materials/material/versions':
              return envelope({
                'items': [version]
              });
            case '/api/v1/material-versions/version':
              return envelope(version);
            case '/api/v1/material-versions/version/knowledge-points':
              return envelope({
                'items': [_point('p1', '互斥')]
              });
            case '/api/v1/recitations':
              creates.add(jsonDecode(request.body) as Json);
              if (creates.length == 1) {
                return envelope({}, 500, 'CREATE_FAILED');
              }
              return envelope(_record(mode: mode));
            case _detail:
              return envelope(_record(mode: mode));
            default:
              fail('Unexpected request: $request');
          }
        }),
      ));
      await tester.pumpWidget(MaterialApp(
          home: MaterialDetailsPage(
        learning: learning,
        student: Student.fromJson(
            {'id': 'student', 'displayName': '同学', 'role': 'STUDENT'}),
        materialId: 'material',
      )));
      await tester.pumpAndSettle();

      final label = mode == 'CHALLENGE' ? '挑战复述' : '提示复述';
      await _tap(tester, label);
      await _tap(tester, label);
      expect(creates, hasLength(2));
      expect(creates.first, {
        'id': matches(RegExp(
            r'^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$')),
        'versionId': 'version',
        'mode': mode,
        'flow': 'F3_V02',
        'body': '',
      });
      expect(creates.last, creates.first);
      expect(find.byType(RecitationPage), findsOneWidget);
      expect(find.byType(TextField), findsOneWidget);
      expect(
          find.text('显示下一条提示'), mode == 'HINT' ? findsOneWidget : findsNothing);
    });
  }

  testWidgets(
      'preassessment fills only missing choices, leaves evidence and retries gaps',
      (tester) async {
    var attempts = 0;
    final pending = Completer<http.Response>();
    final mutations = <String>[];
    await _open(tester, (request) async {
      switch (request.url.path) {
        case _detail:
          return envelope(_record(
              stage: 'ASSESS', revision: 3, body: '互斥', supplement: '等待环'));
        case _pointsPath:
          return envelope({
            'items': [
              _point('p1', '互斥'),
              _point('p2', '循环等待'),
              _point('p3', '破坏等待')
            ]
          });
        case _assessments:
          if (request.method == 'PUT') mutations.add('PUT');
          return envelope({
            'items': [_selected('p1', 'UNSURE')],
            'revision': 4
          });
        case _preassessment:
          attempts++;
          expect(jsonDecode(request.body), {'revision': 4});
          if (attempts == 1) return pending.future;
          return envelope({
            'available': true,
            'revision': 4,
            'items': [
              _suggestion('p1', 'MISSED', '重复理由',
                  source: 'NOT_FOUND', quote: ''),
              _suggestion('p3', 'MISSED', '没有解释如何破坏等待',
                  source: 'NOT_FOUND', quote: ''),
            ],
          });
        default:
          fail('Unexpected request: $request');
      }
    });

    expect(attempts, 1);
    expect(_selection(tester, 'p1'), Assessment.unsure);
    expect(_selection(tester, 'p3'), isNull);
    await _choose(tester, 'p2', Assessment.mastered);
    pending.complete(envelope({
      'available': true,
      'revision': 4,
      'items': [
        _suggestion('unknown', 'MISSED', '外部版本点',
            source: 'NOT_FOUND', quote: ''),
        _suggestion('p3', 'MASTERED', '虚构引文', quote: '找不到的原文'),
        _suggestion('p1', 'MASTERED', '独立说到了互斥'),
        _suggestion('p2', 'UNSURE', '提示后补出',
            source: 'SUPPLEMENT', quote: '等待环'),
      ],
    }));
    await tester.pumpAndSettle();

    expect(_selection(tester, 'p1'), Assessment.unsure);
    expect(_selection(tester, 'p2'), Assessment.mastered);
    expect(_selection(tester, 'p3'), isNull);
    expect(find.textContaining('独立说到了互斥'), findsOneWidget);
    expect(find.textContaining('提示后补出'), findsOneWidget);
    expect(find.textContaining('外部版本点'), findsNothing);
    expect(find.textContaining('虚构引文'), findsNothing);

    await _tap(tester, '重试 AI 预评');
    expect(_selection(tester, 'p3'), Assessment.missed);
    expect(find.textContaining('独立说到了互斥'), findsOneWidget);
    expect(find.textContaining('没有解释如何破坏等待'), findsOneWidget);
    expect(find.textContaining('重复理由'), findsNothing);
    expect(attempts, 2);
    expect(mutations, isEmpty);
  });

  testWidgets(
      'AI unavailable allows partial saving and explicit completion recovers a lost reply',
      (tester) async {
    final actions = <String>[];
    var revision = 5;
    var completed = false;
    var serverItems = <Object>[];
    await _open(tester, (request) async {
      switch (request.url.path) {
        case _detail:
          actions.add('DETAIL');
          return envelope(_record(
              stage: completed ? 'COMPLETE' : 'ASSESS',
              revision: revision,
              body: '首轮原文',
              supplement: '补充原文'));
        case _pointsPath:
          return envelope({
            'items': [_point('p1', '互斥'), _point('p2', '循环等待')]
          });
        case _preassessment:
          expect(jsonDecode(request.body), {'revision': 5});
          return envelope({
            'available': false,
            'revision': 5,
            'items': [],
            'message': 'AI 暂时不可用'
          });
        case _assessments:
          if (request.method == 'PUT') {
            actions.add('PUT');
            final data = jsonDecode(request.body) as Json;
            expect(data['revision'], revision);
            serverItems = List<Object>.from(data['items'] as List);
            revision++;
          }
          return envelope({'items': serverItems, 'revision': revision});
        case _complete:
          expect(jsonDecode(request.body), {'revision': revision});
          expect(serverItems,
              [_selected('p1', 'MASTERED'), _selected('p2', 'MISSED')]);
          actions.add('COMPLETE');
          completed = true;
          revision++;
          return envelope({}, 502, 'LOST_REPLY');
        default:
          fail('Unexpected request: $request');
      }
    });

    expect(find.textContaining('AI 暂时不可用'), findsOneWidget);
    final complete = find.widgetWithText(FilledButton, '确认全部并完成');
    expect(tester.widget<FilledButton>(complete).onPressed, isNull);
    await _choose(tester, 'p1', Assessment.mastered);
    await _tap(tester, '保存自评');
    expect(serverItems, [_selected('p1', 'MASTERED')]);
    expect(completed, isFalse);
    expect(tester.widget<FilledButton>(complete).onPressed, isNull);
    await _choose(tester, 'p2', Assessment.missed);
    await _tap(tester, '保存自评');
    await _tap(tester, '确认全部并完成');

    expect(actions, ['DETAIL', 'PUT', 'PUT', 'PUT', 'COMPLETE', 'DETAIL']);
    expect(find.text('复述已完成'), findsOneWidget);
    expect(find.text('独立复述'), findsOneWidget);
    expect(find.text('后续补充'), findsOneWidget);
    expect(find.text('首轮原文'), findsOneWidget);
    expect(find.text('补充原文'), findsOneWidget);
    expect(find.widgetWithText(TextField, '给 AI 的文字'), findsNothing);
  });

  testWidgets('preassessment rate limit still permits manual selection',
      (tester) async {
    await _open(tester, (request) async {
      switch (request.url.path) {
        case _detail:
          return envelope(_record(stage: 'ASSESS', revision: 5, body: '互斥'));
        case _pointsPath:
          return envelope({
            'items': [_point('p1', '互斥')]
          });
        case _assessments:
          return envelope({'items': [], 'revision': 5});
        case _preassessment:
          return envelope({}, 429, 'TOO_MANY_REQUESTS');
        default:
          fail('Unexpected request: $request');
      }
    });

    expect(find.textContaining('可继续手选或重试'), findsOneWidget);
    await _choose(tester, 'p1', Assessment.mastered);
    final complete = find.widgetWithText(FilledButton, '确认全部并完成');
    expect(tester.widget<FilledButton>(complete).onPressed, isNotNull);
  });

  testWidgets('chat explains, applies a single local change, and can undo it',
      (tester) async {
    var requests = 0;
    await _open(tester, (request) async {
      switch (request.url.path) {
        case _detail:
          return envelope(_record(stage: 'ASSESS', revision: 7, body: '互斥'));
        case _pointsPath:
          return envelope({
            'items': [_point('p1', '互斥'), _point('p2', '循环等待')]
          });
        case _assessments:
          expect(request.method, 'GET');
          return envelope({
            'items': [_selected('p1', 'UNSURE'), _selected('p2', 'MISSED')],
            'revision': 7
          });
        case _preassessment:
          return envelope({'available': true, 'revision': 7, 'items': []});
        case _chat:
          requests++;
          final data = jsonDecode(request.body) as Json;
          expect(data, {
            'revision': 7,
            'selections': [
              _selected('p1', 'UNSURE'),
              _selected('p2', 'MISSED')
            ],
            'message': requests == 1 ? '为什么这项没把握？' : '改成掌握',
            if (requests != 1) 'targetKnowledgePointId': 'p1',
          });
          return envelope({
            'available': true,
            'revision': 7,
            'kind': requests == 1 ? 'EXPLAIN' : 'CHANGE',
            'message': requests == 1 ? '请对照互斥锁的含义。' : '已调整互斥的选择。',
            'knowledgePointId': 'p1',
            if (requests > 1) 'result': 'MASTERED',
          });
        default:
          fail('Unexpected request: $request');
      }
    });

    await _sendChat(tester, '为什么这项没把握？');
    expect(find.textContaining('请对照互斥锁的含义。'), findsOneWidget);
    expect(_selection(tester, 'p1'), Assessment.unsure);
    expect(find.text('撤销改评'), findsNothing);

    final target =
        find.widgetWithText(DropdownButtonFormField<String>, '选择知识点（可选）');
    await tester.ensureVisible(target);
    await tester.tap(target);
    await tester.pumpAndSettle();
    await tester.tap(find.text('互斥').last);
    await tester.pumpAndSettle();
    await _sendChat(tester, '改成掌握');
    expect(_selection(tester, 'p1'), Assessment.mastered);
    expect(_selection(tester, 'p2'), Assessment.missed);
    expect(find.textContaining('互斥：不确定 → 已掌握'), findsOneWidget);

    await _tap(tester, '撤销改评');
    expect(_selection(tester, 'p1'), Assessment.unsure);
    expect(_selection(tester, 'p2'), Assessment.missed);
    expect(find.text('撤销改评'), findsNothing);
    expect(requests, 2);
  });

  testWidgets(
      'a later A to B to A manual edit discards delayed chat changes and invalidates undo',
      (tester) async {
    final pending = Completer<http.Response>();
    const initial = Assessment.unsure;
    final changed = envelope({
      'available': true,
      'revision': 7,
      'kind': 'CHANGE',
      'message': '已改档',
      'knowledgePointId': 'p1',
      'result': 'MASTERED',
    });
    var requests = 0;
    await _open(tester, (request) async {
      switch (request.url.path) {
        case _detail:
          return envelope(_record(stage: 'ASSESS', revision: 7, body: '互斥'));
        case _pointsPath:
          return envelope({
            'items': [_point('p1', '互斥')]
          });
        case _assessments:
          return envelope({
            'items': [_selected('p1', 'UNSURE')],
            'revision': 7
          });
        case _preassessment:
          return envelope({'available': false, 'revision': 7, 'items': []});
        case _chat:
          requests++;
          return requests == 1 ? pending.future : changed;
        default:
          fail('Unexpected request: $request');
      }
    });

    await _sendChat(tester, '把互斥改为掌握');
    await _choose(tester, 'p1', Assessment.missed);
    await _choose(tester, 'p1', initial);
    pending.complete(changed);
    await tester.pumpAndSettle();
    expect(_selection(tester, 'p1'), initial);
    expect(find.textContaining('选择已更新'), findsOneWidget);
    expect(find.textContaining('已改档'), findsNothing);

    await _tap(tester, '发送');
    expect(_selection(tester, 'p1'), Assessment.mastered);
    expect(find.text('撤销改评'), findsOneWidget);
    await _choose(tester, 'p1', Assessment.missed);
    expect(_selection(tester, 'p1'), Assessment.missed);
    expect(find.text('撤销改评'), findsNothing);
  });

  testWidgets(
      'completion conflict preserves local choices and reload prioritizes cross-device saves',
      (tester) async {
    var revision = 5;
    var puts = 0;
    var completes = 0;
    var gets = 0;
    var serverItems = [_selected('p1', 'UNSURE')];
    await _open(tester, (request) async {
      switch (request.url.path) {
        case _detail:
          gets++;
          return envelope(
              _record(stage: 'ASSESS', revision: revision, body: '互斥'));
        case _pointsPath:
          return envelope({
            'items': [_point('p1', '互斥')]
          });
        case _preassessment:
          return envelope(
              {'available': false, 'revision': revision, 'items': []});
        case _assessments:
          if (request.method == 'PUT') {
            puts++;
            expect(jsonDecode(request.body)['revision'], 5);
            revision++;
            serverItems = [_selected('p1', 'MASTERED')];
          }
          return envelope({'items': serverItems, 'revision': revision});
        case _complete:
          completes++;
          expect(jsonDecode(request.body), {'revision': 6});
          revision++;
          serverItems = [_selected('p1', 'MISSED')];
          return envelope({}, 409, 'REVISION_CONFLICT');
        default:
          fail('Unexpected request: $request');
      }
    });

    await _choose(tester, 'p1', Assessment.mastered);
    await _tap(tester, '确认全部并完成');
    expect(puts, 1);
    expect(completes, 1);
    expect(gets, 2);
    expect(_selection(tester, 'p1'), Assessment.mastered);
    expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, '确认全部并完成'))
            .onPressed,
        isNull);
    await _tap(tester, '重新加载自评');
    expect(_selection(tester, 'p1'), Assessment.missed);
    expect(find.text('重新加载前的选择：已掌握'), findsOneWidget);
    expect(puts, 1);
    expect(completes, 1);
  });

  testWidgets(
      'enhanced hint stays single-stage and uses its own evidence source',
      (tester) async {
    final paths = <String>[];
    await _open(tester, (request) async {
      paths.add('${request.method} ${request.url.path}');
      switch (request.url.path) {
        case _detail:
          if (request.method == 'PATCH') {
            expect(jsonDecode(request.body), {
              'flow': 'F3_V02',
              'revision': 1,
              'body': '读取缓存更快。',
            });
            return envelope(
                _record(mode: 'HINT', revision: 2, body: '读取缓存更快。'));
          }
          return envelope(_record(mode: 'HINT'));
        case '/api/v1/material-versions/version/my-keywords':
          return envelope({
            'terms': ['局部性', '命中率']
          });
        case '$_detail/evaluate':
          expect(jsonDecode(request.body), {'flow': 'F3_V02', 'revision': 2});
          return envelope(_record(
              mode: 'HINT', stage: 'ASSESS', revision: 3, body: '读取缓存更快。'));
        case _pointsPath:
          return envelope({
            'items': [_point('p1', '缓存')]
          });
        case _assessments:
          return envelope({'items': [], 'revision': 3});
        case _preassessment:
          return envelope({
            'available': true,
            'revision': 3,
            'items': [
              _suggestion('p1', 'MASTERED', '正确描述了缓存',
                  source: 'HINT', quote: '读取缓存'),
            ],
          });
        default:
          fail('Unexpected request: $request');
      }
    });

    await _tap(tester, '显示下一条提示');
    expect(find.text('局部性'), findsOneWidget);
    expect(find.text('命中率'), findsNothing);
    await _tap(tester, '显示下一条提示');
    expect(find.text('命中率'), findsOneWidget);
    await tester.enterText(find.byType(TextField), '读取缓存更快。');
    await _tap(tester, '进入自评');
    expect(_selection(tester, 'p1'), Assessment.mastered);
    expect(find.textContaining('AI 建议 已掌握 · 提示复述'), findsOneWidget);
    expect(find.text('独立复述'), findsNothing);
    expect(find.text('后续补充'), findsNothing);
    expect(paths.where((path) => path.endsWith('/my-keywords')), hasLength(1));
    expect(paths.indexOf('PATCH $_detail'),
        lessThan(paths.indexOf('POST $_detail/evaluate')));
  });

  testWidgets(
      'confirmed conflict reload can reveal keywords for an already-sealed server draft',
      (tester) async {
    var gets = 0;
    final paths = <String>[];
    await _open(tester, (request) async {
      paths.add(request.url.path);
      switch (request.url.path) {
        case _detail:
          gets++;
          return envelope(gets == 1
              ? _record(body: '首轮旧版')
              : _record(
                  stage: 'SUPPLEMENT',
                  body: '首轮服务器版',
                  supplement: '其他设备写下的补充'));
        case '$_detail/seal-first':
          return envelope({}, 409, 'REVISION_CONFLICT');
        case '$_detail/challenge-keywords':
          return envelope({
            'terms': ['安全显示的词']
          });
        default:
          fail('Unexpected request: $request');
      }
    });

    await tester.enterText(find.byType(TextField), '尚未保存的本地首轮');
    await _tap(tester, '完成首轮，看提示');
    expect(find.text('尚未保存的本地首轮'), findsOneWidget);
    expect(find.text('安全显示的词'), findsNothing);
    await _tap(tester, '重新加载服务器草稿');
    expect(paths, [_detail, '$_detail/seal-first']);
    await _tap(tester, '重新加载');
    expect(paths, [
      _detail,
      '$_detail/seal-first',
      _detail,
      '$_detail/challenge-keywords'
    ]);
    expect(find.text('首轮服务器版'), findsOneWidget);
    expect(find.text('其他设备写下的补充'), findsOneWidget);
    expect(find.text('安全显示的词'), findsOneWidget);
  });

  testWidgets(
      'a cross-device revision conflict from a pending chat requires reload before save',
      (tester) async {
    final pending = Completer<http.Response>();
    var revision = 2;
    var puts = 0;
    await _open(tester, (request) async {
      switch (request.url.path) {
        case _detail:
          return envelope(
              _record(stage: 'ASSESS', revision: revision, body: '互斥'));
        case _pointsPath:
          return envelope({
            'items': [_point('p1', '互斥')]
          });
        case _assessments:
          if (request.method == 'PUT') puts++;
          return envelope({
            'items': [_selected('p1', revision == 2 ? 'UNSURE' : 'MISSED')],
            'revision': revision,
          });
        case _preassessment:
          return envelope(
              {'available': false, 'revision': revision, 'items': []});
        case _chat:
          return pending.future;
        default:
          fail('Unexpected request: $request');
      }
    });

    await _sendChat(tester, '把互斥改成掌握');
    await _choose(tester, 'p1', Assessment.mastered);
    revision++;
    pending.complete(envelope({}, 409, 'REVISION_CONFLICT'));
    await tester.pumpAndSettle();

    expect(_selection(tester, 'p1'), Assessment.mastered);
    expect(find.text('把互斥改成掌握'), findsOneWidget);
    expect(
        tester
            .widget<OutlinedButton>(find.widgetWithText(OutlinedButton, '保存自评'))
            .onPressed,
        isNull);
    await _tap(tester, '重新加载自评');
    expect(_selection(tester, 'p1'), Assessment.missed);
    expect(find.text('重新加载前的选择：已掌握'), findsOneWidget);
    expect(puts, 0);
  });
}
