import 'dart:convert';

import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:zhishi_student/api.dart';

http.Response response(int status, Object? data, {String code = 'OK', String? message}) =>
    http.Response(
      jsonEncode({'code': code, 'message': message ?? code, 'data': data}),
      status,
      headers: {'content-type': 'application/json; charset=utf-8'},
    );

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    FlutterSecureStorage.setMockInitialValues({});
  });

  test('expired access token is refreshed once for concurrent requests', () async {
    var refreshes = 0;
    final api = Api(client: MockClient((request) async {
      if (request.url.path.endsWith('/auth/login')) {
        return response(200, {
          'accessToken': 'old',
          'refreshToken': 'initial',
          'user': {'id': 'student', 'displayName': '学生', 'role': 'STUDENT'},
        });
      }
      if (request.url.path.endsWith('/auth/refresh')) {
        refreshes++;
        expect(jsonDecode(request.body), {'refreshToken': 'initial'});
        return response(200, {'accessToken': 'new', 'refreshToken': 'rotated'});
      }
      if (request.headers['authorization'] == 'Bearer new') {
        return response(200, {'id': 'student'});
      }
      return response(401, null, code: 'UNAUTHENTICATED');
    }));
    await api.saveBase(Uri.parse('https://student.example/api/v1'));
    await api.signIn(account: 'student', password: 'password');

    final responses = await Future.wait([
      api.call('/users/me'),
      api.call('/users/me'),
    ]);

    expect(responses, [{'id': 'student'}, {'id': 'student'}]);
    expect(refreshes, 1);
  });

  test('register validation shows the password rule not the generic envelope', () async {
    final api = Api(client: MockClient((request) async {
      return http.Response(
        jsonEncode({
          'code': 'VALIDATION_ERROR',
          'message': '请求参数不合法',
          'data': null,
          'details': [
            {'field': 'password', 'reason': '密码须为 8 至 25 位，只能含数字、大小写字母和 ! ? - + * / . ^'},
          ],
        }),
        400,
        headers: {'content-type': 'application/json; charset=utf-8'},
      );
    }));
    await api.saveBase(Uri.parse('https://student.example/api/v1'));
    expect(
      () => api.register(account: '2021270251', password: 'short', displayName: '名芝'),
      throwsA(isA<ApiException>().having(
        (error) => error.message,
        'message',
        contains('8 至 25'),
      )),
    );
  });

  test('disabled accounts use a distinct login message', () async {
    final api = Api(client: MockClient((request) async {
      return response(401, null, code: 'ACCOUNT_DISABLED', message: '账号已停用，无法登录');
    }));
    await api.saveBase(Uri.parse('https://student.example/api/v1'));
    expect(
      () => api.signIn(account: 'student', password: 'Ab1!xxxx'),
      throwsA(isA<ApiException>().having(
        (error) => error.message,
        'message',
        '账号已停用，无法登录',
      )),
    );
  });

  test('register does not persist a session', () async {
    var registered = 0;
    final api = Api(client: MockClient((request) async {
      expect(request.url.path, '/api/v1/auth/register');
      expect(request.method, 'POST');
      expect(jsonDecode(request.body), {
        'account': '2021270251',
        'password': 'Ab1!xxxx',
        'displayName': '名芝',
      });
      registered++;
      return response(201, {
        'accessToken': 'must-not-store',
        'refreshToken': 'must-not-store',
        'user': {'id': 'student', 'displayName': '名芝', 'role': 'STUDENT'},
      });
    }));
    await api.saveBase(Uri.parse('http://120.78.121.213:8088/api/v1'));
    await api.register(account: '2021270251', password: 'Ab1!xxxx', displayName: '名芝');
    expect(registered, 1);
    expect(api.hasSession, isFalse);
  });

  test('parseBase accepts the website origin and http demo hosts', () {
    expect(
      Api.parseBase('http://120.78.121.213:8088/'),
      Uri.parse('http://120.78.121.213:8088/api/v1'),
    );
    expect(
      Api.parseBase('http://120.78.121.213:8088'),
      Uri.parse('http://120.78.121.213:8088/api/v1'),
    );
    expect(
      Api.parseBase('http://120.78.121.213:8088/api/v1'),
      Uri.parse('http://120.78.121.213:8088/api/v1'),
    );
    expect(Api.parseBase('not-a-url'), isNull);
  });

  test('changing the API origin clears tokens before sending another request', () async {
    final api = Api(client: MockClient((request) async {
      if (request.url.path.endsWith('/auth/login')) {
        return response(200, {
          'accessToken': 'secret',
          'refreshToken': 'refresh',
          'user': {'id': 'student', 'displayName': '学生', 'role': 'STUDENT'},
        });
      }
      expect(request.headers['authorization'], isNull);
      return response(200, {'id': 'student'});
    }));
    await api.saveBase(Uri.parse('https://first.example/api/v1'));
    await api.signIn(account: 'student', password: 'password');

    await api.saveBase(Uri.parse('https://second.example/api/v1'));
    await api.call('/users/me');

    expect(api.hasSession, isFalse);
  });
}
