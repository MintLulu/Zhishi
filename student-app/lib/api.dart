import 'dart:convert';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';

class ApiException implements Exception {
  ApiException(this.status, this.code, this.message);
  final int status;
  final String code;
  final String message;
  @override
  String toString() => message;
}

class Api {
  Api._();
  static final Api instance = Api._();
  String baseUrl = 'http://127.0.0.1:8080/api/v1';
  String? accessToken;
  String? refreshToken;

  Future<void> load() async {
    final prefs = await SharedPreferences.getInstance();
    baseUrl = prefs.getString('apiBase') ?? baseUrl;
    accessToken = prefs.getString('accessToken');
    refreshToken = prefs.getString('refreshToken');
  }

  Future<void> saveBase(String url) async {
    baseUrl = url;
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString('apiBase', url);
  }

  Future<void> saveSession(Map<String, dynamic> data) async {
    accessToken = data['accessToken'] as String?;
    refreshToken = data['refreshToken'] as String?;
    final prefs = await SharedPreferences.getInstance();
    if (accessToken != null) await prefs.setString('accessToken', accessToken!);
    if (refreshToken != null) await prefs.setString('refreshToken', refreshToken!);
  }

  Future<void> clearSession() async {
    accessToken = null;
    refreshToken = null;
    final prefs = await SharedPreferences.getInstance();
    await prefs.remove('accessToken');
    await prefs.remove('refreshToken');
  }

  Future<dynamic> call(String path, {String method = 'GET', Map<String, dynamic>? body, bool auth = true}) async {
    final response = await http.Request(method, Uri.parse('$baseUrl$path'))
      ..headers['Content-Type'] = 'application/json'
      ..headers['Accept'] = 'application/json';
    if (auth && accessToken != null) response.headers['Authorization'] = 'Bearer $accessToken';
    if (body != null) response.body = jsonEncode(body);
    final streamed = await response.send().timeout(const Duration(seconds: 8));
    final raw = await http.Response.fromStream(streamed);
    final json = raw.body.isEmpty ? <String, dynamic>{} : jsonDecode(raw.body) as Map<String, dynamic>;
    if (raw.statusCode >= 400) {
      throw ApiException(raw.statusCode, '${json['code'] ?? ''}', '${json['message'] ?? '请求失败'}');
    }
    return json['data'];
  }
}
