import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:zhishi_student/api.dart';
import 'package:zhishi_student/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    FlutterSecureStorage.setMockInitialValues({});
  });

  testWidgets('shows login form', (tester) async {
    await tester.pumpWidget(const ZhishiApp());
    await tester.pumpAndSettle();

    expect(find.text('登录智识有方'), findsOneWidget);
    expect(find.text('没有账号，去注册'), findsOneWidget);
  });

  testWidgets('a rejected join code preserves sign-in and opens the class tab', (tester) async {
    var attempts = 0;
    final api = Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient((request) async {
        if (request.url.path.endsWith('/auth/login')) {
          return _response({
            'accessToken': 'access',
            'refreshToken': 'refresh',
            'user': {'id': 'student', 'displayName': '学生甲', 'role': 'STUDENT'},
          });
        }
        if (request.url.path.endsWith('/classes/join')) {
          attempts++;
          expect(jsonDecode(request.body), {'joinCode': 'bad-class-code'});
          return _response(null, status: 403, code: 'FORBIDDEN', message: '班级码无效');
        }
        expect(request.url.path, '/api/v1/classes/mine');
        return _response([]);
      }),
    );

    await tester.pumpWidget(ZhishiApp(api: api));
    await tester.pumpAndSettle();
    final fields = find.byType(TextFormField);
    await tester.enterText(fields.at(0), 'student');
    await tester.enterText(fields.at(1), 'password');
    await tester.enterText(fields.at(2), 'bad-class-code');
    await tester.tap(find.widgetWithText(FilledButton, '登录'));
    await tester.pumpAndSettle();

    expect(api.hasSession, isTrue);
    expect(attempts, 1);
    expect(find.text('入班失败。班级码无效'), findsOneWidget);
    expect(find.text('输入班级码'), findsOneWidget);
  });

  testWidgets('study tab lists the timer against GET /studies', (tester) async {
    var studies = 0;
    final api = Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient((request) async {
        if (request.url.path.endsWith('/auth/login')) {
          return _response({
            'accessToken': 'access',
            'refreshToken': 'refresh',
            'user': {'id': 'student', 'displayName': '学生甲', 'role': 'STUDENT'},
          });
        }
        if (request.url.path.endsWith('/classes/mine')) {
          return _response([]);
        }
        if (request.url.path.endsWith('/studies') && request.method == 'GET') {
          studies++;
          return _response([]);
        }
        fail('unexpected ${request.method} ${request.url.path}');
      }),
    );

    await tester.pumpWidget(ZhishiApp(api: api));
    await tester.pumpAndSettle();
    final fields = find.byType(TextFormField);
    await tester.enterText(fields.at(0), 'student');
    await tester.enterText(fields.at(1), 'password');
    await tester.tap(find.widgetWithText(FilledButton, '登录'));
    await tester.pumpAndSettle();

    await tester.tap(find.text('自习'));
    await tester.pumpAndSettle();

    expect(find.text('开始自习'), findsOneWidget);
    expect(studies, 1);
  });
}

http.Response _response(
  Object? data, {
  int status = 200,
  String code = 'OK',
  String message = 'success',
}) => http.Response(
  jsonEncode({'code': code, 'message': message, 'data': data}),
  status,
  headers: {'content-type': 'application/json; charset=utf-8'},
);
