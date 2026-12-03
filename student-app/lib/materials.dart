import 'dart:math';

import 'package:flutter/material.dart';

import 'api.dart';
import 'learning_api.dart';
import 'recitation.dart';
import 'ui.dart';

class MaterialsSection extends StatefulWidget {
  const MaterialsSection({
    super.key,
    required this.learning,
    required this.classes,
    required this.student,
    required this.onJoin,
  });

  final LearningApi learning;
  final List<Classroom> classes;
  final Student student;
  final VoidCallback onJoin;

  @override
  State<MaterialsSection> createState() => _MaterialsSectionState();
}

class _MaterialsSectionState extends State<MaterialsSection> {
  String? _classId;
  int _page = 1;
  late Future<PageData<MaterialInfo>> _materials;

  @override
  void initState() {
    super.initState();
    if (widget.classes.isNotEmpty) {
      _classId = widget.classes.first.id;
      _materials = widget.learning.materials(1, _classId!);
    }
  }

  void _load({int? page}) => setState(() {
    _page = page ?? _page;
    _materials = widget.learning.materials(_page, _classId!);
  });

  Future<void> _create() async {
    final material = await Navigator.push<MaterialInfo>(
      context,
      MaterialPageRoute(builder: (_) => _MaterialEditor(
        learning: widget.learning,
        classes: widget.classes,
      )),
    );
    if (material == null || !mounted) return;
    _classId = material.classId;
    _load(page: 1);
    await _open(material.id);
  }

  Future<void> _open(String id) async {
    await Navigator.push<void>(context, MaterialPageRoute(builder: (_) => MaterialDetailsPage(
      learning: widget.learning,
      student: widget.student,
      materialId: id,
    )));
    if (mounted) _load();
  }

  String _className(String id) {
    for (final classroom in widget.classes) {
      if (classroom.id == id) return classroom.name;
    }
    return '所属班级';
  }

  @override
  Widget build(BuildContext context) {
    if (widget.classes.isEmpty) {
      return MessagePanel(
        icon: Icons.menu_book_outlined,
        message: '加入班级后可浏览或创建材料。',
        action: TextButton(onPressed: widget.onJoin, child: const Text('前往班级')),
      );
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
          child: Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Text('学习材料', style: Theme.of(context).textTheme.titleLarge),
              FilledButton.tonalIcon(
                onPressed: _create,
                icon: const Icon(Icons.add),
                label: const Text('新建材料'),
              ),
            ],
          ),
        ),
        ClassFilter(
          classes: widget.classes,
          classId: _classId!,
          onChanged: (id) {
            _classId = id;
            _load(page: 1);
          },
        ),
        Expanded(
          child: QueryView(
            future: _materials,
            retry: _load,
            builder: (page) => RefreshIndicator(
              onRefresh: () async {
                _load();
                try {
                  await _materials;
                } catch (_) {
                  // QueryView displays the request failure and provides a retry.
                }
              },
              child: ListView(
                physics: const AlwaysScrollableScrollPhysics(),
                padding: const EdgeInsets.fromLTRB(12, 0, 12, 16),
                children: [
                  if (page.items.isEmpty)
                    const Padding(
                      padding: EdgeInsets.all(20),
                      child: Text('此范围内暂无材料。'),
                    ),
                  for (final material in page.items)
                    Card(
                      child: ListTile(
                        onTap: () => _open(material.id),
                        leading: const Icon(Icons.description_outlined),
                        title: Text(material.title),
                        subtitle: Text([
                          _className(material.classId),
                          material.source,
                          if (material.owner != null) material.owner!,
                        ].join(' · ')),
                        trailing: const Icon(Icons.chevron_right),
                      ),
                    ),
                  PageControls(page: page, onPage: (number) => _load(page: number)),
                ],
              ),
            ),
          ),
        ),
      ],
    );
  }
}

class MaterialDetailsPage extends StatefulWidget {
  const MaterialDetailsPage({
    super.key,
    required this.learning,
    required this.student,
    required this.materialId,
    this.initialVersionId,
  });

  final LearningApi learning;
  final Student student;
  final String materialId;
  final String? initialVersionId;

  @override
  State<MaterialDetailsPage> createState() => _MaterialDetailsPageState();
}

class _MaterialDetailsPageState extends State<MaterialDetailsPage> {
  late Future<(MaterialInfo, List<MaterialVersion>)> _details;
  String? _selected;

  @override
  void initState() {
    super.initState();
    _selected = widget.initialVersionId;
    _details = _load();
  }

  Future<(MaterialInfo, List<MaterialVersion>)> _load() async => (
    await widget.learning.material(widget.materialId),
    await widget.learning.versions(widget.materialId),
  );

  void _reload() => setState(() { _details = _load(); });

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('材料详情'),
      actions: [
        IconButton(tooltip: '刷新材料', onPressed: _reload, icon: const Icon(Icons.refresh)),
      ],
    ),
    body: QueryView(
      future: _details,
      retry: _reload,
      builder: (detail) {
        final (material, versions) = detail;
        final selected = versions.any((version) => version.id == _selected)
            ? _selected!
            : material.currentVersionId;
        final owner = material.ownerId == widget.student.id;
        return Column(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
              child: Row(
                children: [
                  Expanded(
                    child: DropdownButton<String>(
                      value: versions.any((version) => version.id == selected) ? selected : null,
                      isExpanded: true,
                      items: [
                        for (final version in versions)
                          DropdownMenuItem(
                            value: version.id,
                            child: Text(
                              '版本 ${version.number}${version.id == material.currentVersionId ? ' · 当前' : ''}',
                              overflow: TextOverflow.ellipsis,
                            ),
                          ),
                      ],
                      onChanged: (id) => setState(() => _selected = id),
                    ),
                  ),
                  if (owner)
                    IconButton(
                      tooltip: '调整可见范围',
                      onPressed: () => _changeMaterialVisibility(material),
                      icon: const Icon(Icons.visibility_outlined),
                    ),
                ],
              ),
            ),
            Expanded(
              child: _VersionPanel(
                key: ValueKey(selected),
                material: material,
                learning: widget.learning,
                versionId: selected,
                owner: owner,
                onVersionCreated: (id) => setState(() {
                  _selected = id;
                  _details = _load();
                }),
              ),
            ),
          ],
        );
      },
    ),
  );

  Future<void> _changeMaterialVisibility(MaterialInfo material) async {
    final changed = await Navigator.push<bool>(context, MaterialPageRoute(
      builder: (_) => _MaterialVisibilityPage(learning: widget.learning, material: material),
    ));
    if (changed == true && mounted) _reload();
  }
}

class _VersionPanel extends StatefulWidget {
  const _VersionPanel({
    super.key,
    required this.material,
    required this.learning,
    required this.versionId,
    required this.owner,
    required this.onVersionCreated,
  });

  final MaterialInfo material;
  final LearningApi learning;
  final String versionId;
  final bool owner;
  final ValueChanged<String> onVersionCreated;

  @override
  State<_VersionPanel> createState() => _VersionPanelState();
}

class _VersionPanelState extends State<_VersionPanel> {
  late Future<(MaterialVersion, List<KnowledgePoint>)> _snapshot;
  final _pendingDrafts = <RecitationMode, String>{};
  bool _starting = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _snapshot = _load();
  }

  Future<(MaterialVersion, List<KnowledgePoint>)> _load() async => (
    await widget.learning.version(widget.versionId),
    await widget.learning.points(widget.versionId),
  );

  void _reload() => setState(() { _snapshot = _load(); });

  Future<void> _start(RecitationMode mode) async {
    if (_starting) return;
    setState(() {
      _starting = true;
      _error = null;
    });
    try {
      final draft = await widget.learning.createDraft(
        widget.versionId,
        mode,
        enhanced: true,
        id: _pendingDrafts.putIfAbsent(mode, _newDraftId),
      );
      _pendingDrafts.remove(mode);
      if (!mounted) return;
      await Navigator.push<void>(context, MaterialPageRoute(builder: (_) => RecitationPage(
        learning: widget.learning,
        recitationId: draft.id,
      )));
    } catch (error) {
      if (error is ApiException && error.status >= 400 && error.status < 500) {
        _pendingDrafts.remove(mode);
      }
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _starting = false);
    }
  }

  static String _newDraftId() {
    final random = Random.secure();
    final bytes = List.generate(16, (_) => random.nextInt(256));
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    final hex = bytes.map((byte) => byte.toRadixString(16).padLeft(2, '0')).join();
    return [
      hex.substring(0, 8),
      hex.substring(8, 12),
      hex.substring(12, 16),
      hex.substring(16, 20),
      hex.substring(20),
    ].join('-');
  }

  Future<void> _editPoints(List<KnowledgePoint> points) async {
    final saved = await Navigator.push<bool>(context, MaterialPageRoute(
      builder: (_) => _PointsEditor(learning: widget.learning, versionId: widget.versionId, points: points),
    ));
    if (saved == true && mounted) _reload();
  }

  Future<void> _newVersion(MaterialVersion original) async {
    final created = await Navigator.push<String>(context, MaterialPageRoute(
      builder: (_) => _MaterialEditor(
        learning: widget.learning,
        materialId: widget.material.id,
        original: original,
      ),
    ));
    if (created != null && mounted) widget.onVersionCreated(created);
  }

  @override
  Widget build(BuildContext context) => QueryView(
    future: _snapshot,
    retry: _reload,
    builder: (data) {
      final (version, points) = data;
      final available = !_starting && version.status == 'READY' && points.isNotEmpty;
      return ListView(
        padding: const EdgeInsets.fromLTRB(16, 4, 16, 24),
        children: [
          Text(version.title, style: Theme.of(context).textTheme.headlineSmall),
          const SizedBox(height: 8),
          Text([
            version.statusLabel,
            widget.material.visibility.label,
            if (version.createdAt != null) localDate(context, version.createdAt!),
          ].join(' · ')),
          const SizedBox(height: 12),
          ErrorText(_error),
          Wrap(
            spacing: 8,
            runSpacing: 4,
            children: [
              FilledButton.icon(
                onPressed: available ? () => _start(RecitationMode.hint) : null,
                icon: const Icon(Icons.lightbulb_outline),
                label: const Text('提示复述'),
              ),
              FilledButton.tonalIcon(
                onPressed: available ? () => _start(RecitationMode.challenge) : null,
                icon: const Icon(Icons.timer_outlined),
                label: const Text('挑战复述'),
              ),
              OutlinedButton(
                onPressed: _starting ? null : () => Navigator.push<void>(
                  context,
                  MaterialPageRoute(builder: (_) => _KeywordsPage(
                    learning: widget.learning,
                    versionId: widget.versionId,
                  )),
                ),
                child: const Text('我的关键词'),
              ),
              if (widget.owner)
                OutlinedButton(
                  onPressed: _starting || version.status == 'PROCESSING' ? null : () => _editPoints(points),
                  child: Text(switch (version.status) {
                    'AWAITING_CONFIRMATION' => '确认知识点建议',
                    'PROCESSING_FAILED' => '手动添加知识点',
                    _ => '编辑知识点',
                  }),
                ),
              if (widget.owner)
                TextButton(
                  onPressed: _starting ? null : () => _newVersion(version),
                  child: const Text('创建新版本'),
                ),
            ],
          ),
          const SizedBox(height: 20),
          Text('材料正文', style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: 8),
          SelectableText(version.content ?? ''),
          const SizedBox(height: 20),
          Text('知识点', style: Theme.of(context).textTheme.titleMedium),
          if (points.isEmpty)
            const Padding(padding: EdgeInsets.only(top: 8), child: Text('这个版本还没有知识点。')),
          for (final point in points)
            ListTile(
              contentPadding: EdgeInsets.zero,
              dense: true,
              leading: const Icon(Icons.circle, size: 8),
              title: Text(point.text),
              subtitle: point.origin == 'AUTO' ? const Text('自动提取') : null,
            ),
        ],
      );
    },
  );
}

class _MaterialEditor extends StatefulWidget {
  const _MaterialEditor({
    required this.learning,
    this.classes = const [],
    this.materialId,
    this.original,
  });

  final LearningApi learning;
  final List<Classroom> classes;
  final String? materialId;
  final MaterialVersion? original;

  @override
  State<_MaterialEditor> createState() => _MaterialEditorState();
}

class _MaterialEditorState extends State<_MaterialEditor> {
  final _form = GlobalKey<FormState>();
  late final _title = TextEditingController(text: widget.original?.title);
  late final _content = TextEditingController(text: widget.original?.content);
  MaterialVisibility _visibility = MaterialVisibility.private;
  ParseMode _parseMode = ParseMode.manual;
  String? _classId;
  bool _busy = false;
  String? _error;

  @override
  void dispose() {
    _title.dispose();
    _content.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    if (_busy) return;
    if (!_form.currentState!.validate()) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final materialId = widget.materialId;
      final Object created;
      if (materialId == null) {
        created = await widget.learning.createMaterial(
          classId: _classId!,
          title: _title.text.trim(),
          content: _content.text,
          visibility: _visibility,
          parseMode: _parseMode,
        );
      } else {
        created = await widget.learning.createVersion(
          materialId: materialId,
          title: _title.text.trim(),
          content: _content.text,
          parseMode: _parseMode,
        );
      }
      if (mounted) Navigator.pop(context, created);
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(widget.materialId == null ? '新建材料' : '创建新版本')),
    body: Form(
      key: _form,
      child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          if (widget.materialId == null) ...[
            DropdownButtonFormField<String>(
              decoration: const InputDecoration(labelText: '所属班级'),
              initialValue: _classId,
              isExpanded: true,
              validator: (value) => value == null ? '请选择所属班级。' : null,
              items: [
                for (final classroom in widget.classes)
                  DropdownMenuItem(value: classroom.id, child: Text(classroom.name, overflow: TextOverflow.ellipsis)),
              ],
              onChanged: _busy ? null : (id) => setState(() => _classId = id),
            ),
            const SizedBox(height: 12),
            DropdownButtonFormField<MaterialVisibility>(
              decoration: const InputDecoration(labelText: '可见范围'),
              initialValue: _visibility,
              items: [
                for (final option in MaterialVisibility.values)
                  DropdownMenuItem(value: option, child: Text(option.label)),
              ],
              onChanged: _busy ? null : (option) => setState(() => _visibility = option!),
            ),
            const SizedBox(height: 12),
          ],
          TextFormField(
            controller: _title,
            enabled: !_busy,
            maxLength: 160,
            decoration: const InputDecoration(labelText: '标题'),
            validator: (value) => value!.trim().isEmpty ? '请输入标题。' : null,
          ),
          const SizedBox(height: 8),
          TextFormField(
            controller: _content,
            enabled: !_busy,
            minLines: 7,
            maxLines: 16,
            keyboardType: TextInputType.multiline,
            decoration: const InputDecoration(labelText: '材料正文', alignLabelWithHint: true),
            validator: (value) => value!.trim().isEmpty ? '请输入正文。' : null,
          ),
          const SizedBox(height: 12),
          DropdownButtonFormField<ParseMode>(
            decoration: const InputDecoration(labelText: '知识点设置方式'),
            initialValue: _parseMode,
            items: [
              for (final mode in ParseMode.values)
                DropdownMenuItem(value: mode, child: Text(mode.label)),
            ],
            onChanged: _busy ? null : (option) => setState(() => _parseMode = option!),
          ),
          ErrorText(_error),
          const SizedBox(height: 12),
          FilledButton(onPressed: _busy ? null : _save, child: Text(_busy ? '正在保存…' : '保存')),
        ],
      ),
    ),
  );
}

class _MaterialVisibilityPage extends StatefulWidget {
  const _MaterialVisibilityPage({required this.learning, required this.material});

  final LearningApi learning;
  final MaterialInfo material;

  @override
  State<_MaterialVisibilityPage> createState() => _MaterialVisibilityPageState();
}

class _MaterialVisibilityPageState extends State<_MaterialVisibilityPage> {
  late MaterialVisibility _selection = widget.material.visibility;
  bool _busy = false;
  String? _error;

  Future<void> _save() async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await widget.learning.updateMaterialVisibility(widget.material.id, _selection);
      if (mounted) Navigator.pop(context, true);
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('调整可见范围')),
    body: ListView(
      padding: const EdgeInsets.all(16),
      children: [
        DropdownButtonFormField<MaterialVisibility>(
          initialValue: _selection,
          decoration: const InputDecoration(labelText: '可见范围'),
          items: [
            for (final option in MaterialVisibility.values)
              DropdownMenuItem(value: option, child: Text(option.label)),
          ],
          onChanged: _busy ? null : (option) => setState(() => _selection = option!),
        ),
        ErrorText(_error),
        const SizedBox(height: 12),
        FilledButton(
          onPressed: _busy || _selection == widget.material.visibility ? null : _save,
          child: const Text('保存'),
        ),
      ],
    ),
  );
}

class _PointsEditor extends StatefulWidget {
  const _PointsEditor({required this.learning, required this.versionId, required this.points});

  final LearningApi learning;
  final String versionId;
  final List<KnowledgePoint> points;

  @override
  State<_PointsEditor> createState() => _PointsEditorState();
}

class _PointsEditorState extends State<_PointsEditor> {
  final _form = GlobalKey<FormState>();
  late final _rows = <(String?, TextEditingController)>[
    for (final point in widget.points) (point.id, TextEditingController(text: point.text)),
  ];
  final _removed = <TextEditingController>[];
  bool _busy = false;
  String? _error;

  @override
  void dispose() {
    for (final controller in [..._rows.map((row) => row.$2), ..._removed]) {
      controller.dispose();
    }
    super.dispose();
  }

  Future<void> _save() async {
    if (_busy) return;
    if (!_form.currentState!.validate()) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final points = [
        for (final (id, controller) in _rows) PointEdit(id, controller.text.trim()),
      ];
      if (points.any((point) => point.text.isEmpty || point.text.runes.length > 500)) {
        setState(() => _error = '请检查知识点，每项为 1 至 500 字。');
        return;
      }
      await widget.learning.savePoints(widget.versionId, points);
      if (mounted) Navigator.pop(context, true);
    } catch (error) {
      if (!mounted) return;
      setState(() => _error = switch (error) {
        ApiException(code: 'VERSION_IN_USE') => '已有复述使用此版本。请返回材料详情并创建新版本。',
        _ => errorText(error),
      });
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('维护知识点')),
    body: Form(
      key: _form,
      child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          for (var i = 0; i < _rows.length; i++)
            Padding(
              key: ObjectKey(_rows[i].$2),
              padding: const EdgeInsets.only(bottom: 8),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Expanded(child: TextFormField(
                    controller: _rows[i].$2,
                    enabled: !_busy,
                    maxLength: 500,
                    maxLines: 3,
                    minLines: 1,
                    decoration: InputDecoration(labelText: '知识点 ${i + 1}'),
                    validator: (value) => value!.trim().isEmpty ? '请输入知识点，或移除此项。' : null,
                  )),
                  IconButton(
                    tooltip: '移除此知识点',
                    onPressed: _busy ? null : () => setState(() => _removed.add(_rows.removeAt(i).$2)),
                    icon: const Icon(Icons.remove_circle_outline),
                  ),
                ],
              ),
            ),
          OutlinedButton.icon(
            onPressed: _busy ? null : () => setState(() => _rows.add((null, TextEditingController()))),
            icon: const Icon(Icons.add),
            label: const Text('添加知识点'),
          ),
          ErrorText(_error),
          const SizedBox(height: 12),
          FilledButton(onPressed: _busy ? null : _save, child: const Text('保存知识点')),
        ],
      ),
    ),
  );
}

class _KeywordsPage extends StatefulWidget {
  const _KeywordsPage({required this.learning, required this.versionId});

  final LearningApi learning;
  final String versionId;

  @override
  State<_KeywordsPage> createState() => _KeywordsPageState();
}

class _KeywordsPageState extends State<_KeywordsPage> {
  late Future<List<String>> _terms;
  final _text = TextEditingController();
  bool _busy = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _terms = _load();
  }

  Future<List<String>> _load() async {
    final terms = await widget.learning.keywords(widget.versionId);
    if (mounted) _text.text = terms.join('\n');
    return terms;
  }

  @override
  void dispose() {
    _text.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    if (_busy) return;
    final terms = _text.text.split('\n').map((term) => term.trim())
        .where((term) => term.isNotEmpty).toSet().toList();
    if (terms.any((term) => term.runes.length > 120)) {
      setState(() => _error = '每个关键词最多 120 字。');
      return;
    }
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await widget.learning.saveKeywords(widget.versionId, terms);
      if (mounted) Navigator.pop(context);
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('我的关键词')),
    body: QueryView(
      future: _terms,
      retry: () => setState(() { _terms = _load(); }),
      builder: (_) => ListView(
        padding: const EdgeInsets.all(16),
        children: [
          TextField(
            controller: _text,
            enabled: !_busy,
            minLines: 5,
            maxLines: 14,
            keyboardType: TextInputType.multiline,
            decoration: const InputDecoration(
              labelText: '每行一个关键词',
              helperText: '清空后保存即可移除此版本的个人关键词。',
              helperMaxLines: 2,
              alignLabelWithHint: true,
            ),
          ),
          ErrorText(_error),
          const SizedBox(height: 12),
          FilledButton(onPressed: _busy ? null : _save, child: const Text('保存关键词')),
        ],
      ),
    ),
  );
}
