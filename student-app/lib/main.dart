import 'package:flutter/material.dart';

import 'api.dart';
import 'learning_api.dart';
import 'materials.dart';
import 'password_rules.dart';
import 'recitation.dart';
import 'study.dart';
import 'ui.dart';
import 'weak_points.dart';

void main() {
  runApp(const ZhishiApp());
}

class ZhishiApp extends StatefulWidget {
  const ZhishiApp({super.key, this.api});

  final Api? api;

  @override
  State<ZhishiApp> createState() => _ZhishiAppState();
}

class _ZhishiAppState extends State<ZhishiApp> {
  final _navigator = GlobalKey<NavigatorState>();

  @override
  Widget build(BuildContext context) {
    final scheme = ColorScheme.fromSeed(
      seedColor: const Color(0xFF0B706A),
      surface: const Color(0xFFFFFFFF),
    );
    return MaterialApp(
      title: '智识有方',
      navigatorKey: _navigator,
      theme: ThemeData(
        colorScheme: scheme,
        useMaterial3: true,
        platform: TargetPlatform.iOS,
        scaffoldBackgroundColor: const Color(0xFFF2F2F7),
        appBarTheme: const AppBarTheme(
          centerTitle: true,
          elevation: 0,
          scrolledUnderElevation: 0,
          backgroundColor: Color(0xF5F9F9FB),
          foregroundColor: Color(0xFF16232E),
          surfaceTintColor: Colors.transparent,
          titleTextStyle: TextStyle(
            fontSize: 17,
            fontWeight: FontWeight.w600,
            color: Color(0xFF16232E),
            letterSpacing: -0.3,
          ),
          shape: Border(bottom: BorderSide(color: Color(0x1F3C3C43), width: 0.5)),
        ),
        cardTheme: CardThemeData(
          color: Colors.white,
          elevation: 0,
          surfaceTintColor: Colors.transparent,
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(14),
            side: const BorderSide(color: Color(0x1F3C3C43), width: 0.5),
          ),
        ),
        navigationBarTheme: NavigationBarThemeData(
          height: 64,
          backgroundColor: const Color(0xF5F9F9FB),
          surfaceTintColor: Colors.transparent,
          indicatorColor: const Color(0x1F0B706A),
          labelTextStyle: WidgetStateProperty.resolveWith(
            (states) => TextStyle(
              fontSize: 11,
              fontWeight: states.contains(WidgetState.selected) ? FontWeight.w600 : FontWeight.w500,
              color: states.contains(WidgetState.selected) ? const Color(0xFF0B706A) : const Color(0xFF6B7785),
            ),
          ),
        ),
        filledButtonTheme: FilledButtonThemeData(
          style: FilledButton.styleFrom(
            minimumSize: const Size(0, 46),
            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
            textStyle: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
          ),
        ),
        outlinedButtonTheme: OutlinedButtonThemeData(
          style: OutlinedButton.styleFrom(
            minimumSize: const Size(0, 44),
            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
            side: const BorderSide(color: Color(0x293C3C43)),
          ),
        ),
        inputDecorationTheme: InputDecorationTheme(
          filled: true,
          fillColor: Colors.white,
          contentPadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 13),
          border: OutlineInputBorder(
            borderRadius: BorderRadius.circular(12),
            borderSide: const BorderSide(color: Color(0x293C3C43), width: 0.8),
          ),
          enabledBorder: OutlineInputBorder(
            borderRadius: BorderRadius.circular(12),
            borderSide: const BorderSide(color: Color(0x293C3C43), width: 0.8),
          ),
          focusedBorder: OutlineInputBorder(
            borderRadius: BorderRadius.circular(12),
            borderSide: const BorderSide(color: Color(0xFF0B706A), width: 1.5),
          ),
        ),
        dialogTheme: DialogThemeData(
          backgroundColor: const Color(0xFFFDFDFF),
          surfaceTintColor: Colors.transparent,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
        ),
        dividerTheme: const DividerThemeData(color: Color(0x1F3C3C43), thickness: 0.5, space: 1),
      ),
      home: AuthGate(api: widget.api ?? Api.instance, navigator: _navigator),
    );
  }
}

class AuthGate extends StatefulWidget {
  const AuthGate({super.key, required this.api, required this.navigator});

  final Api api;
  final GlobalKey<NavigatorState> navigator;

  @override
  State<AuthGate> createState() => _AuthGateState();
}

class _AuthGateState extends State<AuthGate> {
  late Future<Student?> _restoring;
  Student? _student;
  String? _loginMessage;
  String? _joinCode;
  String? _joinError;
  bool _restored = false;
  bool _signingOut = false;

  @override
  void initState() {
    super.initState();
    _restoring = _restore();
    widget.api.sessionExpired.addListener(_sessionExpired);
  }

  @override
  void dispose() {
    widget.api.sessionExpired.removeListener(_sessionExpired);
    super.dispose();
  }

  Future<Student?> _restore() async {
    try {
      await widget.api.load();
      if (widget.api.hasSession) {
        final student = await widget.api.currentUser();
        if (student.role == 'STUDENT') {
          _student = student;
        } else {
          await widget.api.signOut();
          _loginMessage = '请使用学生账号登录。';
        }
      }
      _restored = true;
      return _student;
    } on ApiException catch (error) {
      if (error.status != 401) rethrow;
      _loginMessage = '会话已过期，请重新登录。';
      _restored = true;
      return null;
    }
  }

  void _sessionExpired() {
    if (!mounted || !_restored) return;
    widget.navigator.currentState?.popUntil((route) => route.isFirst);
    setState(() {
      _student = null;
      _joinCode = null;
      _joinError = null;
      if (!_signingOut) _loginMessage = '会话已过期，请重新登录。';
    });
  }

  Future<void> _signOut() async {
    if (_signingOut) return;
    setState(() => _signingOut = true);
    try {
      await widget.api.signOut();
      if (!mounted) return;
      setState(() {
        _student = null;
        _joinCode = null;
        _joinError = null;
        _loginMessage = null;
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _student = null;
        _loginMessage = '会话存储无法清理，请重试。';
      });
    } finally {
      if (mounted) setState(() => _signingOut = false);
    }
  }

  Future<void> _returnToLogin() async {
    if (_signingOut) return;
    setState(() => _signingOut = true);
    try {
      await widget.api.clearSession();
      if (!mounted) return;
      setState(() {
        _student = null;
        _restored = true;
        _loginMessage = null;
      });
    } catch (error) {
      if (mounted) notice(context, errorText(error));
    } finally {
      if (mounted) setState(() => _signingOut = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    if (_restored) return _body();
    return FutureBuilder<Student?>(
      future: _restoring,
      builder: (context, snapshot) {
        if (snapshot.connectionState != ConnectionState.done) {
          return const Scaffold(body: Center(child: CircularProgressIndicator()));
        }
        if (!snapshot.hasError) return _body();
        return Scaffold(
          appBar: AppBar(title: const Text('智识有方')),
          body: MessagePanel(
            icon: Icons.cloud_off_outlined,
            message: errorText(snapshot.error!),
            action: Wrap(
              children: [
                TextButton(
                  onPressed: _signingOut ? null : () => setState(() { _restoring = _restore(); }),
                  child: const Text('重试'),
                ),
                TextButton(onPressed: _signingOut ? null : _returnToLogin, child: const Text('返回登录')),
              ],
            ),
          ),
        );
      },
    );
  }

  Widget _body() {
    final student = _student;
    if (student == null) {
      return AuthPage(
        api: widget.api,
        initialMessage: _loginMessage,
        onSignedIn: (student, joinCode, joinError) => setState(() {
          _student = student;
          _joinCode = joinCode;
          _joinError = joinError;
          _loginMessage = null;
        }),
      );
    }
    return HomeScreen(
      key: ValueKey(student.id),
      student: student,
      learning: LearningApi(widget.api),
      initialJoinCode: _joinCode,
      initialJoinError: _joinError,
      signingOut: _signingOut,
      onSignOut: _signOut,
    );
  }
}

class AuthPage extends StatefulWidget {
  const AuthPage({super.key, required this.api, this.initialMessage, required this.onSignedIn});

  final Api api;
  final String? initialMessage;
  final void Function(Student student, String? joinCode, String? joinError) onSignedIn;

  @override
  State<AuthPage> createState() => _AuthPageState();
}

class _AuthPageState extends State<AuthPage> {
  final _form = GlobalKey<FormState>();
  final _account = TextEditingController();
  final _name = TextEditingController();
  final _password = TextEditingController();
  final _joinCode = TextEditingController();
  late final TextEditingController _apiBase;

  bool _register = false;
  bool _busy = false;
  String? _error;
  String? _success;

  @override
  void initState() {
    super.initState();
    _apiBase = TextEditingController(text: widget.api.baseUrl?.toString() ?? Api.defaultSite);
  }

  @override
  void dispose() {
    _account.dispose();
    _name.dispose();
    _password.dispose();
    _joinCode.dispose();
    _apiBase.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    if (_busy) return;
    if (!_form.currentState!.validate()) return;
    setState(() {
      _busy = true;
      _error = null;
      _success = null;
    });
    final code = _joinCode.text.trim();
    try {
      await widget.api.saveBase(Api.parseBase(_apiBase.text)!);
      if (_register) {
        await widget.api.register(
          account: _account.text.trim(),
          password: _password.text,
          displayName: _name.text.trim(),
        );
        if (!mounted) return;
        _password.clear();
        setState(() {
          _register = false;
          _busy = false;
          _success = '注册成功，请登录';
        });
        return;
      }
      final student = await widget.api.signIn(
        account: _account.text.trim(),
        password: _password.text,
      );
      if (student.role != 'STUDENT') {
        await widget.api.signOut();
        throw ApiException(403, 'FORBIDDEN', '请使用学生账号登录。');
      }
      String? joinError;
      if (code.isNotEmpty) {
        try {
          await LearningApi(widget.api).join(code);
        } catch (error) {
          if (!widget.api.hasSession) rethrow;
          joinError = errorText(error);
        }
      }
      if (mounted) widget.onSignedIn(student, joinError == null ? null : code, joinError);
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted && _busy) setState(() => _busy = false);
    }
  }

  Widget _field(
    TextEditingController controller,
    String label, {
    bool secret = false,
    IconData? icon,
    TextInputType? keyboard,
    String? helper,
    int? maxLength,
    String? Function(String?)? validator,
    Iterable<String>? autofillHints,
  }) => Padding(
    padding: const EdgeInsets.only(bottom: 12),
    child: TextFormField(
      controller: controller,
      enabled: !_busy,
      obscureText: secret,
      obscuringCharacter: '*',
      autocorrect: !secret,
      enableSuggestions: !secret,
      maxLength: maxLength,
      keyboardType: keyboard,
      decoration: InputDecoration(
        labelText: label,
        helperText: helper,
        helperMaxLines: 2,
        prefixIcon: icon == null ? null : Icon(icon, size: 20),
        counterText: '',
      ),
      validator: validator,
      autofillHints: autofillHints,
    ),
  );

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final banner = _success ?? _error ?? widget.initialMessage;
    final ok = _success != null;
    return Scaffold(
      backgroundColor: const Color(0xFFF3F7F6),
      appBar: AppBar(
        title: Text(_register ? '创建学习账号' : '登录智识有方'),
        backgroundColor: const Color(0xFFF3F7F6),
      ),
      body: Form(
        key: _form,
        child: AutofillGroup(
          child: ListView(
            padding: const EdgeInsets.fromLTRB(24, 8, 24, 24),
            children: [
              Center(
                child: Container(
                  width: 72,
                  height: 72,
                  decoration: BoxDecoration(
                    color: scheme.primary,
                    borderRadius: BorderRadius.circular(20),
                  ),
                  child: const Icon(Icons.menu_book_rounded, color: Colors.white, size: 36),
                ),
              ),
              const SizedBox(height: 16),
              Text(
                '智识有方',
                textAlign: TextAlign.center,
                style: TextStyle(
                  fontSize: 22,
                  fontWeight: FontWeight.w700,
                  color: scheme.primary,
                  letterSpacing: 0.4,
                ),
              ),
              const SizedBox(height: 6),
              Text(
                _register ? '用学号或邮箱创建账号，设置登录密码' : '用学号或邮箱登录，继续复述与自习',
                textAlign: TextAlign.center,
                style: const TextStyle(fontSize: 14, color: Color(0xFF5B6B73)),
              ),
              const SizedBox(height: 28),
              _field(_account, '学号或邮箱',
                icon: Icons.person_outline,
                validator: (value) => value!.trim().isEmpty ? '请输入学号或邮箱。' : null,
                autofillHints: const [AutofillHints.username]),
              if (_register)
                _field(_name, '显示名',
                  icon: Icons.badge_outlined,
                  validator: (value) => value!.trim().isEmpty ? '请输入显示名。' : null),
              _field(_password, '密码',
                secret: true,
                icon: Icons.lock_outline,
                maxLength: _register ? 25 : null,
                validator: (value) => PasswordRules.validate(value, registering: _register),
                autofillHints: [_register ? AutofillHints.newPassword : AutofillHints.password]),
              if (_register)
                Padding(
                  padding: const EdgeInsets.only(bottom: 12),
                  child: Text(
                    PasswordRules.hint,
                    style: const TextStyle(fontSize: 13, height: 1.4, color: Color(0xFF5B6B73)),
                  ),
                ),
              if (!_register) _field(_joinCode, '班级码（可选）', icon: Icons.group_outlined),
              _field(_apiBase, 'API 地址（可只填网站，如 http://主机:8088）',
                icon: Icons.dns_outlined,
                keyboard: TextInputType.url,
                validator: (value) => Api.parseBase(value!) == null
                    ? '请输入 http 或 https 地址，例如 http://120.78.121.213:8088'
                    : null),
              if (banner != null)
                Padding(
                  padding: const EdgeInsets.only(bottom: 12),
                  child: Text(
                    banner,
                    style: TextStyle(color: ok ? scheme.primary : scheme.error, fontSize: 14),
                  ),
                ),
              FilledButton(
                onPressed: _busy ? null : _submit,
                child: Text(_busy ? '请稍候…' : (_register ? '注册' : '登录')),
              ),
              TextButton(
                onPressed: _busy ? null : () => setState(() {
                  _register = !_register;
                  _error = null;
                  _success = null;
                }),
                child: Text(_register ? '已有账号，去登录' : '没有账号，去注册'),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class HomeScreen extends StatefulWidget {
  const HomeScreen({
    super.key,
    required this.student,
    required this.learning,
    required this.signingOut,
    required this.onSignOut,
    this.initialJoinCode,
    this.initialJoinError,
  });

  final Student student;
  final LearningApi learning;
  final bool signingOut;
  final Future<void> Function() onSignOut;
  final String? initialJoinCode;
  final String? initialJoinError;

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  late Future<List<Classroom>> _classes;
  String? _joinCode;
  String? _joinError;
  int _tab = 0;

  @override
  void initState() {
    super.initState();
    _classes = widget.learning.classrooms();
    _joinCode = widget.initialJoinCode;
    _joinError = widget.initialJoinError;
    if (_joinError != null) _tab = 3;
  }

  Future<void> _join() async {
    final joined = await Navigator.of(context).push<Classroom>(MaterialPageRoute(
      builder: (_) => _JoinPage(learning: widget.learning, initialCode: _joinCode),
    ));
    if (joined == null || !mounted) return;
    setState(() {
      _classes = widget.learning.classrooms();
      _joinCode = null;
      _joinError = null;
    });
    notice(context, '已加入${joined.name}');
  }

  void _retryClasses() => setState(() { _classes = widget.learning.classrooms(); });

  Widget _classList() => Column(
    crossAxisAlignment: CrossAxisAlignment.stretch,
    children: [
      Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(widget.student.displayName, style: Theme.of(context).textTheme.headlineSmall),
            const SizedBox(height: 12),
            ErrorText(_joinError == null ? null : '入班失败。$_joinError'),
            FilledButton.icon(
              onPressed: _join,
              icon: const Icon(Icons.group_add_outlined),
              label: const Text('输入班级码'),
            ),
          ],
        ),
      ),
      Expanded(
        child: QueryView(
          future: _classes,
          retry: _retryClasses,
          builder: (classes) => classes.isEmpty
              ? const MessagePanel(icon: Icons.groups_outlined, message: '你还没有加入班级。')
              : ListView(
                  padding: const EdgeInsets.symmetric(horizontal: 16),
                  children: [
                    for (final classroom in classes)
                      ListTile(leading: const Icon(Icons.groups_outlined), title: Text(classroom.name)),
                  ],
                ),
        ),
      ),
    ],
  );

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('智识有方'),
      actions: [
        IconButton(
          tooltip: '退出登录',
          onPressed: widget.signingOut ? null : widget.onSignOut,
          icon: const Icon(Icons.logout),
        ),
      ],
    ),
    body: SafeArea(
      child: switch (_tab) {
        3 => _classList(),
        4 => StudySection(learning: widget.learning),
        _ => QueryView(
            future: _classes,
            retry: _retryClasses,
            builder: (classes) => switch (_tab) {
              0 => MaterialsSection(
                  learning: widget.learning,
                  classes: classes,
                  student: widget.student,
                  onJoin: () => setState(() => _tab = 3),
                ),
              1 => DraftsSection(learning: widget.learning, classes: classes),
              _ => WeakPointsSection(
                  learning: widget.learning,
                  classes: classes,
                  student: widget.student,
                ),
            },
          ),
      },
    ),
    bottomNavigationBar: NavigationBar(
      selectedIndex: _tab,
      onDestinationSelected: (value) => setState(() => _tab = value),
      destinations: const [
        NavigationDestination(icon: Icon(Icons.menu_book_outlined), label: '材料'),
        NavigationDestination(icon: Icon(Icons.edit_note), label: '草稿'),
        NavigationDestination(icon: Icon(Icons.flag_outlined), label: '薄弱点'),
        NavigationDestination(icon: Icon(Icons.groups_outlined), label: '班级'),
        NavigationDestination(icon: Icon(Icons.timer_outlined), label: '自习'),
      ],
    ),
  );
}

class _JoinPage extends StatefulWidget {
  const _JoinPage({required this.learning, this.initialCode});
  final LearningApi learning;
  final String? initialCode;

  @override
  State<_JoinPage> createState() => _JoinPageState();
}

class _JoinPageState extends State<_JoinPage> {
  late final _code = TextEditingController(text: widget.initialCode);
  final _form = GlobalKey<FormState>();
  bool _busy = false;
  String? _error;

  @override
  void dispose() {
    _code.dispose();
    super.dispose();
  }

  Future<void> _join() async {
    if (_busy) return;
    if (!_form.currentState!.validate()) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final classroom = await widget.learning.join(_code.text.trim());
      if (mounted) Navigator.pop(context, classroom);
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('加入班级')),
    body: Form(
      key: _form,
      child: ListView(
        padding: const EdgeInsets.all(24),
        children: [
          TextFormField(
            controller: _code,
            enabled: !_busy,
            decoration: const InputDecoration(labelText: '班级码'),
            validator: (value) => value!.trim().isEmpty ? '请输入班级码。' : null,
          ),
          ErrorText(_error),
          const SizedBox(height: 12),
          FilledButton(onPressed: _busy ? null : _join, child: const Text('加入班级')),
        ],
      ),
    ),
  );
}
