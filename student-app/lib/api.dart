import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';

typedef Json = Map<String, dynamic>;

class ApiException implements Exception {
  ApiException(this.status, this.code, this.message);
  final int status;
  final String code;
  final String message;

  @override
  String toString() => message;
}

class Student {
  Student.fromJson(Json json)
    : id = json['id'] as String,
      displayName = (json['displayName'] ?? json['account']) as String,
      role = json['role'] as String;

  final String id;
  final String displayName;
  final String role;
}

class _Session {
  _Session.fromJson(Json json)
    : access = json['accessToken'] as String,
      refresh = json['refreshToken'] as String;

  final String access;
  final String refresh;

  Json forEndpoint(Uri endpoint) => {
    'endpoint': endpoint.toString(),
    'accessToken': access,
    'refreshToken': refresh,
  };
}

class Api {
  Api({http.Client? client, Uri? baseUrl})
    : _client = client ?? http.Client(),
      _baseUrl = baseUrl ?? parseBase(const String.fromEnvironment('ZHISHI_API_BASE_URL'));

  static final Api instance = Api();
  static const defaultSite = 'http://120.78.121.213:8088';
  static const _credentials = FlutterSecureStorage();
  static const _sessionKey = 'studentSessionV1';

  final http.Client _client;
  Uri? _baseUrl;
  _Session? _session;
  Future<void>? _refreshing;
  Future<void> _storage = Future<void>.value();
  int _sessionEpoch = 0;
  final sessionExpired = ValueNotifier(0);

  Uri? get baseUrl => _baseUrl;
  bool get hasSession => _session != null;

  static Uri? parseBase(String input) {
    final url = Uri.tryParse(input.trim());
    if (url == null ||
        (url.scheme != 'https' && url.scheme != 'http') ||
        url.host.isEmpty ||
        url.userInfo.isNotEmpty ||
        url.hasQuery ||
        url.hasFragment) {
      return null;
    }
    var path = url.path.replaceFirst(RegExp(r'/+$'), '');
    if (path.isEmpty) {
      path = '/api/v1';
    } else if (path == '/api') {
      path = '/api/v1';
    } else if (!path.endsWith('/api/v1')) {
      path = '$path/api/v1';
    }
    return url.replace(path: path);
  }

  Future<void> load() async {
    final prefs = await SharedPreferences.getInstance();
    _baseUrl = parseBase(prefs.getString('apiBase') ?? '') ?? _baseUrl;
    // Retire the credentials stored by the original F1 client in plaintext.
    await prefs.remove('accessToken');
    await prefs.remove('refreshToken');
    if (_baseUrl == null) return;
    final stored = await _credentials.read(key: _sessionKey);
    if (stored == null) return;
    try {
      final json = jsonDecode(stored) as Json;
      if (json['endpoint'] == _baseUrl.toString()) {
        _session = _Session.fromJson(json);
        return;
      }
    } on FormatException {
      // The stored session cannot be restored. A fresh login is required.
    } on TypeError {
      // Older or incomplete credentials cannot be used.
    }
    await _credentials.delete(key: _sessionKey);
  }

  Future<void> saveBase(Uri url) async {
    if (_baseUrl == url) return;
    await clearSession();
    final prefs = await SharedPreferences.getInstance();
    if (!await prefs.setString('apiBase', url.toString())) {
      throw ApiException(0, 'STORAGE_ERROR', '无法保存 API 地址，请重试。');
    }
    _baseUrl = url;
  }

  Future<void> register({
    required String account,
    required String password,
    required String displayName,
  }) async {
    await call(
      '/auth/register',
      method: 'POST',
      auth: false,
      body: {
        'account': account,
        'password': password,
        'displayName': displayName,
      },
    );
  }

  Future<Student> signIn({
    required String account,
    required String password,
  }) async {
    final endpoint = _baseUrl;
    final epoch = _sessionEpoch;
    final data = await call(
      '/auth/login',
      method: 'POST',
      auth: false,
      body: {
        'account': account,
        'password': password,
      },
    ) as Json;
    final student = Student.fromJson(data['user'] as Json);
    final session = _Session.fromJson(data);
    if (endpoint == null) throw _signedOut();
    await _persistSession(session, endpoint, epoch);
    if (_sessionEpoch != epoch) throw _signedOut();
    _sessionEpoch++;
    _session = session;
    return student;
  }

  Future<Student> currentUser() async =>
      Student.fromJson(await call('/users/me') as Json);

  Future<void> signOut() async {
    try {
      await call('/auth/logout', method: 'POST');
    } on ApiException {
      // Device sign-out must work when the server is unavailable.
    } finally {
      await clearSession();
    }
  }

  Future<void> clearSession() async {
    _sessionEpoch++;
    _session = null;
    _refreshing = null;
    await _changeStorage(() => _credentials.delete(key: _sessionKey));
  }

  Future<void> _changeStorage(Future<void> Function() change) {
    final next = _storage.then((_) => change());
    _storage = next.catchError((Object _) {});
    return next;
  }

  Future<void> _persistSession(_Session session, Uri endpoint, int epoch) =>
      _changeStorage(() {
        if (_sessionEpoch != epoch || _baseUrl != endpoint) throw _signedOut();
        return _credentials.write(
          key: _sessionKey,
          value: jsonEncode(session.forEndpoint(endpoint)),
        );
      });

  Future<dynamic> call(
    String path, {
    String method = 'GET',
    Json? body,
    Map<String, String>? query,
    bool auth = true,
    Duration timeout = const Duration(seconds: 12),
  }) async {
    final endpoint = _baseUrl;
    if (endpoint == null) {
      throw ApiException(0, 'API_ADDRESS_REQUIRED', '请先设置服务端 API 地址。');
    }
    final sent = auth ? _session : null;
    final epoch = _sessionEpoch;
    final uri = endpoint.replace(path: '${endpoint.path}$path', queryParameters: query);
    try {
      return await _send(uri, method, body, sent?.access, timeout: timeout);
    } on ApiException catch (error) {
      if (sent == null || error.status != 401) rethrow;
      if (_sessionEpoch != epoch || _session == null) throw _signedOut();
      if (identical(sent, _session)) {
        await _refresh(endpoint, sent, epoch);
      }
      if (_sessionEpoch != epoch || _session == null) throw _signedOut();
      try {
        return await _send(uri, method, body, _session!.access, timeout: timeout);
      } on ApiException catch (retryError) {
        if (retryError.status == 401 && _sessionEpoch == epoch) {
          await _expire();
        }
        rethrow;
      }
    }
  }

  Future<void> _refresh(Uri endpoint, _Session sent, int epoch) async {
    final existing = _refreshing;
    if (existing != null) return existing;
    final refreshing = _rotate(endpoint, sent, epoch);
    _refreshing = refreshing;
    try {
      await refreshing;
    } finally {
      if (identical(_refreshing, refreshing)) _refreshing = null;
    }
  }

  Future<void> _rotate(Uri endpoint, _Session sent, int epoch) async {
    final uri = endpoint.replace(path: '${endpoint.path}/auth/refresh');
    try {
      final data = await _send(uri, 'POST', {'refreshToken': sent.refresh}, null);
      final next = _Session.fromJson(data as Json);
      await _persistSession(next, endpoint, epoch);
      if (_sessionEpoch != epoch) throw _signedOut();
      _session = next;
    } on ApiException catch (error) {
      if (error.status == 401 && _sessionEpoch == epoch) await _expire();
      rethrow;
    }
  }

  Future<void> _expire() async {
    try {
      await clearSession();
    } finally {
      sessionExpired.value++;
    }
  }

  static ApiException _signedOut() =>
      ApiException(401, 'UNAUTHENTICATED', '会话已结束，请重新登录。');

  Future<dynamic> _send(
    Uri uri,
    String method,
    Json? body,
    String? bearer, {
    Duration timeout = const Duration(seconds: 12),
  }) async {
    final request = http.Request(method, uri)
      ..followRedirects = false
      ..headers.addAll({
        'Accept': 'application/json',
        if (body != null) 'Content-Type': 'application/json; charset=utf-8',
        if (bearer != null) 'Authorization': 'Bearer $bearer',
      });
    if (body != null) request.body = jsonEncode(body);

    final http.Response raw;
    try {
      raw = await _client.send(request).then(http.Response.fromStream)
          .timeout(timeout);
    } on TimeoutException {
      throw ApiException(0, 'TIMEOUT', '请求超时，请重试。');
    } on http.ClientException {
      throw ApiException(0, 'OFFLINE', '无法连接服务端，请检查网络与 API 地址后重试。');
    }

    Json? json;
    try {
      final decoded = jsonDecode(utf8.decode(raw.bodyBytes));
      if (decoded is Json) json = decoded;
    } on FormatException {
      // A proxy or an old service can return a non-JSON error page.
    }
    if (raw.statusCode >= 200 && raw.statusCode < 300 && json?['code'] == 'OK') {
      return json!['data'];
    }
    throw ApiException(
      raw.statusCode,
      json?['code'] as String? ?? 'INVALID_RESPONSE',
      _errorMessage(raw.statusCode, json),
    );
  }
}

String _errorMessage(int status, Json? json) {
  if (json?['code'] == 'ACCOUNT_DISABLED') return '账号已停用，无法登录';
  final details = json?['details'];
  if (details is List) {
    final reasons = details
        .whereType<Map>()
        .map((item) => item['reason'])
        .whereType<String>()
        .where((reason) => reason.isNotEmpty)
        .toList();
    if (reasons.isNotEmpty) return reasons.join('；');
  }
  return json?['message'] as String? ?? switch (status) {
    401 => '会话已结束，请重新登录。',
    403 => '你没有权限执行此操作。',
    _ => '服务端响应异常，请重试。',
  };
}

String errorText(Object error) => switch (error) {
  ApiException(:final message) => message,
  _ => '暂时无法完成操作，请重试。',
};
