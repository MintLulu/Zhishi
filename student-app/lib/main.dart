import 'package:flutter/material.dart';
import 'api.dart';

void main() {
  runApp(const ZhishiApp());
}

class ZhishiApp extends StatelessWidget {
  const ZhishiApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: '智识有方',
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: const Color(0xFF28755D)),
        useMaterial3: true,
      ),
      home: const AuthGate(),
    );
  }
}

class AuthGate extends StatefulWidget {
  const AuthGate({super.key});
  @override
  State<AuthGate> createState() => _AuthGateState();
}

class _AuthGateState extends State<AuthGate> {
  Map<String, dynamic>? user;
  bool loading = true;

  @override
  void initState() {
    super.initState();
    _restore();
  }

  Future<void> _restore() async {
    await Api.instance.load();
    if (Api.instance.accessToken != null) {
      try {
        final me = await Api.instance.call('/users/me');
        setState(() {
          user = Map<String, dynamic>.from(me as Map);
          loading = false;
        });
        return;
      } catch (_) {
        await Api.instance.clearSession();
      }
    }
    setState(() => loading = false);
  }

  @override
  Widget build(BuildContext context) {
    if (loading) {
      return const Scaffold(body: Center(child: CircularProgressIndicator()));
    }
    if (user == null) {
      return AuthPage(onSignedIn: (next) => setState(() => user = next));
    }
    return HomeScreen(user: user!, onSignOut: () async {
      try {
        await Api.instance.call('/auth/logout', method: 'POST');
      } catch (_) {}
      await Api.instance.clearSession();
      setState(() => user = null);
    });
  }
}

class AuthPage extends StatefulWidget {
  const AuthPage({super.key, required this.onSignedIn});
  final ValueChanged<Map<String, dynamic>> onSignedIn;
  @override
  State<AuthPage> createState() => _AuthPageState();
}

class _AuthPageState extends State<AuthPage> {
  final account = TextEditingController();
  final name = TextEditingController();
  final password = TextEditingController();
  final joinCode = TextEditingController(text: 'DEMO-JOIN-2026');
  final apiBase = TextEditingController();
  bool register = false;
  bool busy = false;
  String? error;

  @override
  void initState() {
    super.initState();
    apiBase.text = Api.instance.baseUrl;
  }

  Future<void> submit() async {
    setState(() {
      busy = true;
      error = null;
    });
    try {
      await Api.instance.saveBase(apiBase.text.trim());
      final path = register ? '/auth/register' : '/auth/login';
      final body = {
        'account': account.text.trim(),
        'password': password.text,
        if (register) 'displayName': name.text.trim(),
      };
      final data = await Api.instance.call(path, method: 'POST', body: body, auth: false) as Map<String, dynamic>;
      await Api.instance.saveSession(data);
      if (joinCode.text.trim().isNotEmpty) {
        await Api.instance.call('/classes/join', method: 'POST', body: {'joinCode': joinCode.text.trim()});
      }
      final me = Map<String, dynamic>.from(data['user'] as Map);
      widget.onSignedIn(me);
    } catch (e) {
      setState(() => error = e.toString());
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: Text(register ? '创建学习账号' : '登录智识有方')),
      body: ListView(
        padding: const EdgeInsets.all(24),
        children: [
          TextField(controller: account, decoration: const InputDecoration(labelText: '账号')),
          if (register) TextField(controller: name, decoration: const InputDecoration(labelText: '显示名')),
          TextField(controller: password, obscureText: true, decoration: const InputDecoration(labelText: '密码')),
          TextField(controller: joinCode, decoration: const InputDecoration(labelText: '班级码（可空）')),
          TextField(controller: apiBase, decoration: const InputDecoration(labelText: 'API 地址')),
          const SizedBox(height: 12),
          if (error != null) Text(error!, style: const TextStyle(color: Colors.red)),
          const SizedBox(height: 12),
          FilledButton(
            onPressed: busy ? null : submit,
            child: Text(busy ? '请稍候…' : (register ? '注册并入班' : '登录')),
          ),
          TextButton(
            onPressed: () => setState(() => register = !register),
            child: Text(register ? '已有账号，去登录' : '没有账号，去注册'),
          ),
        ],
      ),
    );
  }
}

class HomeScreen extends StatelessWidget {
  const HomeScreen({super.key, required this.user, required this.onSignOut});
  final Map<String, dynamic> user;
  final Future<void> Function() onSignOut;

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('智识有方'),
        actions: [IconButton(onPressed: onSignOut, icon: const Icon(Icons.logout))],
      ),
      body: Center(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              const Icon(Icons.menu_book_outlined, size: 44),
              const SizedBox(height: 16),
              Text('已登录：${user['displayName'] ?? user['account']}', style: const TextStyle(fontSize: 20)),
              const SizedBox(height: 8),
              Text('角色 ${user['role']} · F1 注册/登录/入班已接通。材料与复述由后续板块接入。'),
            ],
          ),
        ),
      ),
    );
  }
}
