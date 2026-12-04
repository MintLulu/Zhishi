import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:zhishi_student/api.dart';
import 'package:zhishi_student/learning_api.dart';
import 'package:zhishi_student/main.dart';

const endpoint = 'https://provider.example/v1/chat/completions';
const protocol = 'OPENAI_CHAT_COMPLETIONS';
const dummyKey = 'synthetic-mobile-connection-key';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    FlutterSecureStorage.setMockInitialValues({});
  });

  testWidgets('opens, saves, tests and deletes a personal AI connection', (
    tester,
  ) async {
    var configured = false;
    final operations = <String>[];
    final api = Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient((request) async {
        switch (request.url.path) {
          case '/api/v1/auth/login':
            return _response({
              'accessToken': 'access',
              'refreshToken': 'refresh',
              'user': {
                'id': 'student',
                'displayName': '测试学生',
                'role': 'STUDENT'
              },
            });
          case '/api/v1/classes/mine':
            return _response([]);
          case '/api/v1/ai/settings':
            if (request.method == 'PUT') {
              expect(jsonDecode(request.body), {
                'protocol': protocol,
                'endpoint': endpoint,
                'model': 'fixture-model',
                'apiKey': dummyKey,
              });
              configured = true;
              operations.add('save');
            } else if (request.method == 'DELETE') {
              configured = false;
              operations.add('delete');
            }
            return _response({
              'configured': configured,
              'storageReady': true,
              'presets': <Json>[],
              if (configured) ...{
                'protocol': protocol,
                'endpoint': endpoint,
                'model': 'fixture-model',
              },
            });
          case '/api/v1/ai/settings/test':
            expect(request.method, 'POST');
            expect(request.body, isEmpty);
            expect(configured, isTrue);
            operations.add('test');
            return _response({'available': true});
          default:
            fail('unexpected ${request.method} ${request.url.path}');
        }
      }),
    );

    await _openSettings(tester, api);
    expect(find.text('尚未保存 API 密钥'), findsOneWidget);
    final endpointField = find.widgetWithText(TextFormField, '服务地址');
    final modelField = find.widgetWithText(TextFormField, '模型');
    final keyField = find.widgetWithText(TextFormField, 'API 密钥');
    await tester.enterText(endpointField, endpoint);
    await tester.enterText(modelField, 'fixture-model');
    await tester.enterText(keyField, dummyKey);
    final editableKey =
        find.descendant(of: keyField, matching: find.byType(EditableText));
    expect(tester.widget<EditableText>(editableKey).obscureText, isTrue);
    final save = find.widgetWithText(FilledButton, '保存连接');
    await tester.ensureVisible(save);
    await tester.tap(save);
    await tester.pumpAndSettle();
    expect(find.textContaining('已保存 API 密钥'), findsOneWidget);
    expect(tester.widget<EditableText>(editableKey).controller.text, isEmpty);

    final test = find.widgetWithText(OutlinedButton, '测试已保存的连接');
    await tester.ensureVisible(test);
    await tester.tap(test);
    await tester.pumpAndSettle();
    expect(find.text('连接测试通过'), findsOneWidget);
    final delete = find.widgetWithText(TextButton, '删除连接');
    await tester.ensureVisible(delete);
    await tester.tap(delete);
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(TextButton, '删除'));
    await tester.pumpAndSettle();
    expect(find.text('尚未保存 API 密钥'), findsOneWidget);
    expect(tester.widget<OutlinedButton>(test).onPressed, isNull);
    expect(operations, ['save', 'test', 'delete']);
  });

  testWidgets('HTTP 非回环 API 停用密钥输入并拒绝写入', (tester) async {
    var writes = 0;
    final api = Api(
      baseUrl: Uri.parse('http://192.0.2.44/api/v1'),
      client: MockClient((request) async {
        switch (request.url.path) {
          case '/api/v1/auth/login':
            return _response({
              'accessToken': 'access',
              'refreshToken': 'refresh',
              'user': {
                'id': 'student',
                'displayName': '测试学生',
                'role': 'STUDENT'
              },
            });
          case '/api/v1/classes/mine':
            return _response([]);
          case '/api/v1/ai/settings':
            if (request.method == 'PUT') writes++;
            return _response({
              'configured': true,
              'storageReady': true,
              'protocol': protocol,
              'endpoint': endpoint,
              'model': 'fixture-model',
              'presets': <Json>[],
            });
          default:
            fail('unexpected request');
        }
      }),
    );

    await _openSettings(tester, api);
    expect(find.text('请通过 HTTPS 或本机回环地址连接智识有方后保存密钥。'), findsOneWidget);
    final keyField = find.widgetWithText(TextFormField, 'API 密钥');
    final keyInput =
        find.descendant(of: keyField, matching: find.byType(TextField));
    expect(tester.widget<TextField>(keyInput).enabled, isFalse);
    expect(
        tester
            .widget<FilledButton>(
              find.widgetWithText(FilledButton, '保存连接'),
            )
            .onPressed,
        isNull);

    await expectLater(
      LearningApi(api).saveAiSettings(
          protocol: protocol,
          endpoint: endpoint,
          model: 'fixture-model',
          apiKey: dummyKey),
      throwsA(isA<ApiException>().having(
          (error) => error.code, 'code', 'AI_SETTINGS_INSECURE_TRANSPORT')),
    );
    expect(writes, 0);
  });

  testWidgets('不可解密的已保存连接仍能删除', (tester) async {
    var stored = true;
    var deletions = 0;
    final api = Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient((request) async {
        switch (request.url.path) {
          case '/api/v1/auth/login':
            return _response({
              'accessToken': 'access',
              'refreshToken': 'refresh',
              'user': {
                'id': 'student',
                'displayName': '测试学生',
                'role': 'STUDENT'
              },
            });
          case '/api/v1/classes/mine':
            return _response([]);
          case '/api/v1/ai/settings':
            if (request.method == 'DELETE') {
              stored = false;
              deletions++;
            }
            return _response({
              'configured': false,
              'storageReady': false,
              'presets': <Json>[],
              if (stored) ...{
                'protocol': protocol,
                'endpoint': endpoint,
                'model': 'fixture-model',
              },
            });
          default:
            fail('unexpected request');
        }
      }),
    );
    await _openSettings(tester, api);
    expect(find.text('已保存的 API 密钥不可用'), findsOneWidget);
    final delete = find.widgetWithText(TextButton, '删除连接');
    await tester.ensureVisible(delete);
    await tester.tap(delete);
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(TextButton, '删除'));
    await tester.pumpAndSettle();

    expect(find.text('尚未保存 API 密钥'), findsOneWidget);
    expect(delete, findsNothing);
    expect(deletions, 1);
  });
}

Future<void> _openSettings(WidgetTester tester, Api api) async {
  await tester.pumpWidget(ZhishiApp(api: api));
  await tester.pumpAndSettle();
  final loginFields = find.byType(TextFormField);
  await tester.enterText(loginFields.at(0), 'student');
  await tester.enterText(loginFields.at(1), 'password');
  await tester.tap(find.widgetWithText(FilledButton, '登录'));
  await tester.pumpAndSettle();
  await tester.tap(find.byTooltip('AI 连接设置'));
  await tester.pumpAndSettle();
}

http.Response _response(Object? data) => http.Response(
      jsonEncode({'code': 'OK', 'message': '', 'data': data}),
      200,
      headers: {'content-type': 'application/json; charset=utf-8'},
    );
