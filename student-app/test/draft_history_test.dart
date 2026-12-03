import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:zhishi_student/api.dart';
import 'package:zhishi_student/main.dart';

const _historyPath = '/api/v1/recitations';
const _draftsPath = '$_historyPath/drafts';
const _oldDraftId = 'older-draft';
const _oldDraftTitle = '旧草稿材料';
const _oldDraftBody = '这份正文保存在旧草稿中。';
const _newDraftTitle = '近期草稿材料';

void main() {
  setUp(() {
    SharedPreferences.setMockInitialValues({});
    FlutterSecureStorage.setMockInitialValues({});
  });

  testWidgets('draft tab opens the original record from a later summary page', (
    tester,
  ) async {
    final draftQueries = <Map<String, String>>[];
    final details = <String>[];

    await _openDraftTab(tester, (request) {
      if (request.url.path == _historyPath) {
        return _response([
          for (var i = 0; i < 250; i++)
            {..._summary('completed-$i', '近期已完成'), 'state': 'COMPLETE'},
        ]);
      }
      if (request.url.path == _draftsPath) {
        final query = request.url.queryParameters;
        draftQueries.add(query);
        return query['cursor'] == null
            ? _page([_summary('new-draft', _newDraftTitle)], 'next-page')
            : _page([_summary(_oldDraftId, _oldDraftTitle)], null);
      }
      details.add(request.url.path);
      return _response({
        'id': _oldDraftId,
        'versionId': 'old-version',
        'mode': 'CHALLENGE',
        'state': 'DRAFT',
        'stage': 'DRAFT',
        'flow': 'F3_V02',
        'revision': 2,
        'body': _oldDraftBody,
      });
    });

    expect(find.text(_newDraftTitle), findsOneWidget);
    expect(find.text(_oldDraftTitle), findsOneWidget);
    expect(details, isEmpty);
    expect(draftQueries, [
      {'classId': 'class'},
      {'classId': 'class', 'cursor': 'next-page'},
    ]);

    await tester.tap(find.text(_oldDraftTitle));
    await tester.pumpAndSettle();

    expect(details, ['$_historyPath/$_oldDraftId']);
    expect(find.text(_oldDraftBody), findsOneWidget);
    expect(find.text('完成首轮，看提示'), findsOneWidget);
  });

  testWidgets('draft tab shows the empty state for an exhausted empty page', (
    tester,
  ) async {
    final paths = <String>[];
    await _openDraftTab(tester, (request) {
      paths.add(request.url.path);
      return request.url.path == _historyPath ? _response([]) : _page([], null);
    });

    expect(paths, [_draftsPath]);
    expect(find.text('此班级暂无复述草稿。'), findsOneWidget);
    expect(find.text('重试'), findsNothing);
  });

  testWidgets('draft tab retries the whole list after a later page fails', (
    tester,
  ) async {
    var failed = false;
    final cursors = <String?>[];
    await _openDraftTab(tester, (request) {
      if (request.url.path == _historyPath) return _response([]);
      expect(request.url.path, _draftsPath);
      final cursor = request.url.queryParameters['cursor'];
      cursors.add(cursor);
      if (cursor == null) {
        return _page([_summary('new-draft', _newDraftTitle)], 'next-page');
      }
      if (!failed) {
        failed = true;
        return _response(
          null,
          status: 503,
          code: 'TEST_ERROR',
          message: '下一页读取失败',
        );
      }
      return _page([_summary(_oldDraftId, _oldDraftTitle)], null);
    });

    expect(find.text('下一页读取失败'), findsOneWidget);
    expect(find.text(_newDraftTitle), findsNothing);
    expect(find.text('此班级暂无复述草稿。'), findsNothing);

    await tester.tap(find.text('重试'));
    await tester.pumpAndSettle();

    expect(find.text(_newDraftTitle), findsOneWidget);
    expect(find.text(_oldDraftTitle), findsOneWidget);
    expect(cursors, [null, 'next-page', null, 'next-page']);
  });

  testWidgets('draft tab stops when cursors cycle and offers retry', (
    tester,
  ) async {
    final cursors = <String?>[];
    await _openDraftTab(tester, (request) {
      if (request.url.path == _historyPath) return _response([]);
      expect(request.url.path, _draftsPath);
      final cursor = request.url.queryParameters['cursor'];
      cursors.add(cursor);
      if (cursors.length > 3) fail('draft cursor was requested again');
      return _page(
        [_summary('draft-${cursors.length}', _newDraftTitle)],
        cursor == 'a' ? 'b' : 'a',
      );
    });

    expect(cursors, [null, 'a', 'b']);
    expect(find.text('重试'), findsOneWidget);
    expect(find.text(_newDraftTitle), findsNothing);
  });
}

Future<void> _openDraftTab(
  WidgetTester tester,
  http.Response Function(http.Request request) handleDraft,
) async {
  final api = Api(
    baseUrl: Uri.parse('https://student.example/api/v1'),
    client: MockClient((request) async {
      switch (request.url.path) {
        case '/api/v1/auth/login':
          return _response({
            'accessToken': 'access',
            'refreshToken': 'refresh',
            'user': {'id': 'student', 'displayName': '学生甲', 'role': 'STUDENT'},
          });
        case '/api/v1/classes/mine':
          return _response([
            {
              'class': {'id': 'class', 'name': '测试班'}
            },
          ]);
        case '/api/v1/materials':
          return _response({'items': [], 'page': 1, 'size': 20, 'total': 0});
        default:
          expect(request.method, 'GET');
          return handleDraft(request);
      }
    }),
  );
  await tester.pumpWidget(ZhishiApp(api: api));
  await tester.pumpAndSettle();

  final fields = find.byType(TextFormField);
  await tester.enterText(fields.at(0), 'student');
  await tester.enterText(fields.at(1), 'password');
  await tester.tap(find.widgetWithText(FilledButton, '登录'));
  await tester.pumpAndSettle();
  await tester.tap(find.text('草稿'));
  await tester.pumpAndSettle();
}

Json _summary(String id, String title) => {
      'id': id,
      'title': title,
      'version': 1,
      'mode': 'CHALLENGE',
      'state': 'DRAFT',
      'flow': 'F3_V02',
    };

http.Response _page(List<Json> items, String? nextCursor) =>
    _response({'items': items, 'nextCursor': nextCursor});

http.Response _response(
  Object? data, {
  int status = 200,
  String code = 'OK',
  String message = 'success',
}) =>
    http.Response(
      jsonEncode({'code': code, 'message': message, 'data': data}),
      status,
      headers: {'content-type': 'application/json; charset=utf-8'},
    );
