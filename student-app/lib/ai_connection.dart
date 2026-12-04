import 'package:flutter/material.dart';

import 'learning_api.dart';
import 'ui.dart';

const _protocols = {
  'OPENAI_CHAT_COMPLETIONS': 'OpenAI 兼容',
  'ANTHROPIC_MESSAGES': 'Anthropic Messages',
};

class AiConnectionPage extends StatefulWidget {
  const AiConnectionPage({super.key, required this.learning});

  final LearningApi learning;

  @override
  State<AiConnectionPage> createState() => _AiConnectionPageState();
}

class _AiConnectionPageState extends State<AiConnectionPage> {
  final _form = GlobalKey<FormState>();
  final _endpoint = TextEditingController();
  final _model = TextEditingController();
  final _apiKey = TextEditingController();
  var _protocol = _protocols.keys.first;
  AiConnectionSettings? _settings;
  bool _busy = false;
  String? _error;
  String? _notice;

  bool get _canSave =>
      widget.learning.canWriteAiSettings && _settings?.storageReady == true;

  AiConnectionPreset? get _preset => _settings?.presets
      .where((preset) =>
          preset.endpoint == _endpoint.text.trim() &&
          preset.protocol == _protocol)
      .firstOrNull;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void dispose() {
    _endpoint.dispose();
    _model.dispose();
    _apiKey.dispose();
    super.dispose();
  }

  Future<void> _act(Future<void> Function() operation, String failure) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
      _notice = null;
    });
    try {
      await operation();
    } catch (_) {
      if (mounted) setState(() => _error = failure);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _apply(AiConnectionSettings settings, {String? notice}) {
    if (!mounted) return;
    setState(() {
      _settings = settings;
      _protocol = settings.protocol ?? _protocols.keys.first;
      _endpoint.text = settings.endpoint ?? '';
      _model.text = settings.model ?? '';
      _apiKey.clear();
      _notice = notice;
    });
  }

  Future<void> _load() => _act(() async {
        _apply(await widget.learning.aiSettings());
      }, '无法读取 AI 连接设置，请重试。');

  void _choosePreset(String? id) {
    final selected =
        _settings?.presets.where((preset) => preset.id == id).firstOrNull;
    setState(() {
      if (selected != null) _protocol = selected.protocol;
      _endpoint.text = selected?.endpoint ?? '';
      _model.text = selected?.model ?? '';
      _apiKey.clear();
    });
  }

  Future<void> _save() async {
    if (!_canSave || _busy || !_form.currentState!.validate()) return;
    final apiKey = _apiKey.text.trim();
    _apiKey.clear();
    await _act(() async {
      final saved = await widget.learning.saveAiSettings(
        protocol: _protocol,
        endpoint: _endpoint.text.trim(),
        model: _model.text.trim(),
        apiKey: apiKey,
      );
      _apply(saved, notice: '连接已保存');
    }, '保存失败，请核对地址、模型和 API 密钥。更换服务时可能需要重新输入密钥。');
  }

  Future<void> _test() => _act(() async {
        final available = await widget.learning.testAiConnection();
        if (!mounted) return;
        setState(() {
          if (available) {
            _notice = '连接测试通过';
          } else {
            _error = '连接测试失败，请核对已保存的服务地址、模型和密钥。';
          }
        });
      }, '连接测试暂不可用，请稍后重试。');

  Future<void> _delete() async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('删除当前账号保存的 AI 连接？'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('取消'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('删除'),
          ),
        ],
      ),
    );
    if (!mounted || confirmed != true) return;
    await _act(() async {
      _apply(await widget.learning.deleteAiSettings(), notice: '连接已删除');
    }, '删除失败，请重试。');
  }

  Widget _select(
          String label,
          String value,
          List<DropdownMenuItem<String>> items,
          ValueChanged<String?> onChanged) =>
      InputDecorator(
        decoration: InputDecoration(labelText: label),
        child: DropdownButtonHideUnderline(
          child: DropdownButton<String>(
            value: value,
            isExpanded: true,
            isDense: true,
            items: items,
            onChanged: _busy || !_canSave ? null : onChanged,
          ),
        ),
      );

  @override
  Widget build(BuildContext context) {
    final settings = _settings;
    final hasSaved = settings != null &&
        (settings.configured || (settings.endpoint?.isNotEmpty ?? false));
    final preset = _preset;
    final editable = !_busy && _canSave;
    return Scaffold(
      appBar: AppBar(title: const Text('AI 连接')),
      body: SafeArea(
        child: Form(
          key: _form,
          child: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              if (settings == null && _busy) const LinearProgressIndicator(),
              if (settings != null) ...[
                if (settings.configured)
                  const Text('已保存 API 密钥 ••••••••',
                      semanticsLabel: '已保存 API 密钥')
                else
                  Text(hasSaved ? '已保存的 API 密钥不可用' : '尚未保存 API 密钥'),
                if (!settings.storageReady)
                  const Text('服务端暂无法保存或使用 API 密钥。')
                else if (!widget.learning.canWriteAiSettings)
                  const Text('请通过 HTTPS 或本机回环地址连接智识有方后保存密钥。')
                else if (hasSaved && !settings.configured)
                  const Text('请重新输入 API 密钥以恢复连接。'),
                const SizedBox(height: 12),
                _select(
                    '服务预设',
                    preset?.id ?? '',
                    [
                      const DropdownMenuItem(value: '', child: Text('自定义连接')),
                      for (final item in settings.presets)
                        DropdownMenuItem(
                            value: item.id, child: Text(item.label)),
                    ],
                    _choosePreset),
                const SizedBox(height: 12),
                _select('协议', _protocol, [
                  for (final item in _protocols.entries)
                    DropdownMenuItem(value: item.key, child: Text(item.value)),
                ], (value) {
                  if (value == null) return;
                  setState(() {
                    _protocol = value;
                    _apiKey.clear();
                  });
                }),
                const SizedBox(height: 12),
                TextFormField(
                  controller: _endpoint,
                  enabled: editable,
                  keyboardType: TextInputType.url,
                  decoration: const InputDecoration(labelText: '服务地址'),
                  onChanged: (_) => setState(_apiKey.clear),
                  validator: (value) {
                    final uri = Uri.tryParse(value!.trim());
                    return uri?.scheme == 'https' && uri!.host.isNotEmpty
                        ? null
                        : '服务地址须使用 HTTPS。';
                  },
                ),
                const SizedBox(height: 12),
                TextFormField(
                  controller: _model,
                  enabled: editable,
                  decoration:
                      InputDecoration(labelText: '模型', hintText: preset?.model),
                  validator: (value) =>
                      value!.trim().isEmpty && preset?.model == null
                          ? '请输入模型。'
                          : null,
                ),
                const SizedBox(height: 12),
                TextFormField(
                  controller: _apiKey,
                  enabled: editable,
                  obscureText: true,
                  autocorrect: false,
                  enableSuggestions: false,
                  enableIMEPersonalizedLearning: false,
                  decoration: InputDecoration(
                      labelText: 'API 密钥',
                      hintText: settings.configured ? '填入新密钥可替换' : null),
                  validator: (value) =>
                      !settings.configured && value!.trim().isEmpty
                          ? '请输入 API 密钥。'
                          : null,
                ),
                const SizedBox(height: 12),
                Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    FilledButton(
                      onPressed: editable ? _save : null,
                      child: const Text('保存连接'),
                    ),
                    OutlinedButton(
                      onPressed:
                          !_busy && settings.configured && settings.storageReady
                              ? _test
                              : null,
                      child: const Text('测试已保存的连接'),
                    ),
                    if (hasSaved)
                      TextButton(
                          onPressed: _busy ? null : _delete,
                          child: const Text('删除连接')),
                  ],
                ),
              ],
              ErrorText(_error),
              if (_notice != null)
                Semantics(liveRegion: true, child: Text(_notice!)),
              if (settings == null && _error != null)
                TextButton(onPressed: _load, child: const Text('重试读取 AI 连接')),
            ],
          ),
        ),
      ),
    );
  }
}
