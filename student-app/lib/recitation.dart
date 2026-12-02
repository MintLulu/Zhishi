import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import 'api.dart';
import 'learning_api.dart';
import 'ui.dart';

class DraftsSection extends StatefulWidget {
  const DraftsSection({super.key, required this.learning, required this.classes});
  final LearningApi learning;
  final List<Classroom> classes;

  @override
  State<DraftsSection> createState() => _DraftsSectionState();
}

class _DraftsSectionState extends State<DraftsSection> {
  late String _classId;
  late Future<List<RecitationSummary>> _drafts;

  @override
  void initState() {
    super.initState();
    if (widget.classes.isNotEmpty) {
      _classId = widget.classes.first.id;
      _drafts = widget.learning.drafts(_classId);
    }
  }

  void _reload() => setState(() { _drafts = widget.learning.drafts(_classId); });

  Future<void> _open(RecitationSummary draft) async {
    await Navigator.push<void>(context, MaterialPageRoute(builder: (_) => RecitationPage(
      learning: widget.learning,
      recitationId: draft.id,
    )));
    if (mounted) _reload();
  }

  @override
  Widget build(BuildContext context) {
    if (widget.classes.isEmpty) {
      return const MessagePanel(icon: Icons.edit_note, message: '加入班级后可开始复述。');
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
          child: Text('复述草稿', style: Theme.of(context).textTheme.titleLarge),
        ),
        ClassFilter(
          classes: widget.classes,
          classId: _classId,
          onChanged: (id) {
            _classId = id;
            _reload();
          },
        ),
        Expanded(
          child: QueryView(
            future: _drafts,
            retry: _reload,
            builder: (items) => RefreshIndicator(
              onRefresh: () async {
                _reload();
                try {
                  await _drafts;
                } catch (_) {
                  // QueryView displays the request failure and provides a retry.
                }
              },
              child: ListView(
                physics: const AlwaysScrollableScrollPhysics(),
                padding: const EdgeInsets.all(12),
                children: [
                  if (items.isEmpty)
                    const Padding(padding: EdgeInsets.all(20), child: Text('此班级暂无复述草稿。')),
                  for (final draft in items)
                    Card(
                      child: ListTile(
                        leading: const Icon(Icons.edit_note),
                        title: Text(draft.title),
                        subtitle: Text([
                          draft.mode.label,
                          '版本 ' + draft.version.toString(),
                          if (draft.updatedAt != null) localDate(context, draft.updatedAt!),
                        ].join(' · ')),
                        onTap: () => _open(draft),
                        trailing: const Icon(Icons.chevron_right),
                      ),
                    ),
                ],
              ),
            ),
          ),
        ),
      ],
    );
  }
}

class RecitationPage extends StatefulWidget {
  const RecitationPage({
    super.key,
    required this.learning,
    required this.recitationId,
  });

  final LearningApi learning;
  final String recitationId;

  @override
  State<RecitationPage> createState() => _RecitationPageState();
}

class _RecitationPageState extends State<RecitationPage> {
  late Future<Recitation> _record;

  @override
  void initState() {
    super.initState();
    _record = _load();
  }

  Future<Recitation> _load() => widget.learning.recitation(widget.recitationId);

  void _onCompleted(Recitation record) => setState(() { _record = Future.value(record); });

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('复述')),
    body: QueryView(
      future: _record,
      retry: () => setState(() { _record = _load(); }),
      builder: (record) => record.canEditBody
          ? _DraftEditor(learning: widget.learning, draft: record, onCompleted: _onCompleted)
          : _AssessmentForm(learning: widget.learning, record: record, onCompleted: _onCompleted),
    ),
  );
}

class _DraftEditor extends StatefulWidget {
  const _DraftEditor({
    required this.learning,
    required this.draft,
    required this.onCompleted,
  });

  final LearningApi learning;
  final Recitation draft;
  final ValueChanged<Recitation> onCompleted;

  @override
  State<_DraftEditor> createState() => _DraftEditorState();
}

class _DraftEditorState extends State<_DraftEditor> {
  late Recitation _draft = widget.draft;
  late final TextEditingController _body = TextEditingController(text: _draft.body);
  List<String>? _hints;
  int _revealed = 0;
  bool _gettingHint = false;
  bool _busy = false;
  bool _conflict = false;
  String? _error;
  String? _hintError;

  bool get _dirty => _body.text != _draft.body;

  @override
  void dispose() {
    _body.dispose();
    super.dispose();
  }

  Future<void> _hint() async {
    if (_gettingHint || _draft.mode != RecitationMode.hint) return;
    setState(() {
      _gettingHint = true;
      _hintError = null;
    });
    try {
      final hints = _hints ?? await widget.learning.keywords(_draft.versionId);
      if (!mounted) return;
      setState(() {
        _hints = hints;
        if (_revealed < hints.length) _revealed++;
      });
    } catch (error) {
      if (mounted) setState(() => _hintError = errorText(error));
    } finally {
      if (mounted) setState(() => _gettingHint = false);
    }
  }

  Future<bool> _save() async {
    if (!_dirty) return true;
    try {
      final saved = await widget.learning.saveDraft(_draft, _body.text);
      if (mounted) {
        setState(() {
          _draft = saved;
          if (_body.text != saved.body) _body.text = saved.body;
        });
      }
      return mounted;
    } catch (error) {
      if (!mounted) return false;
      setState(() {
        _conflict = error is ApiException && error.status == 409;
        _error = error is ApiException && error.code == 'REVISION_CONFLICT'
            ? '服务器已有更新版本。你的编辑仍在下方，可先复制，或重新加载服务器草稿。'
            : errorText(error);
      });
      return false;
    }
  }

  Future<void> _saveDraft() async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      if (await _save() && mounted) notice(context, '草稿已保存');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _reload() async {
    if (_dirty && !await confirm(
      context,
      title: '重新加载服务器草稿',
      message: '这会替换当前未保存的正文。你可以取消并先复制当前编辑。',
      action: '重新加载',
    )) {
      return;
    }
    if (!mounted) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final current = await widget.learning.recitation(_draft.id);
      if (!mounted) return;
      if (!current.canEditBody) {
        widget.onCompleted(current);
        return;
      }
      setState(() {
        _draft = current;
        _body.text = current.body;
        _conflict = false;
      });
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _continueToAssessment() async {
    if (_busy) return;
    if (_body.text.trim().isEmpty) {
      setState(() => _error = '请先写下你的复述。');
      return;
    }
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      if (!await _save() || !mounted) return;
      final assessing = await widget.learning.startAssessment(_draft);
      if (mounted) widget.onCompleted(assessing);
    } catch (error) {
      if (mounted) {
        setState(() {
          _conflict = error is ApiException && error.status == 409;
          _error = error is ApiException && error.code == 'REVISION_CONFLICT'
              ? '服务器已有更新版本。你的编辑仍在下方，可先复制，或重新加载服务器草稿。'
              : errorText(error);
        });
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _leaveWithoutSaving() async {
    if (_busy) return;
    if (await confirm(
      context,
      title: '离开复述',
      message: '未保存的编辑将丢失，已保存草稿仍可恢复。',
      action: '离开',
    ) && mounted) {
      Navigator.pop(context);
    }
  }

  @override
  Widget build(BuildContext context) {
    final hints = _hints;
    return PopScope(
      canPop: !_busy && !_dirty,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) _leaveWithoutSaving();
      },
      child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          Text(_draft.mode.label, style: Theme.of(context).textTheme.headlineSmall),
          const SizedBox(height: 12),
          ErrorText(_error),
          if (_conflict)
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton.icon(
                onPressed: _busy ? null : _reload,
                icon: const Icon(Icons.refresh),
                label: const Text('重新加载服务器草稿'),
              ),
            ),
          if (_draft.mode == RecitationMode.hint) ...[
            if (hints != null && hints.isEmpty) const Text('此版本还没有个人关键词。'),
            if (hints != null && _revealed > 0)
              Wrap(
                spacing: 6,
                children: [for (final term in hints.take(_revealed)) Chip(label: Text(term))],
              ),
            if (hints == null || _revealed < hints.length)
              Align(
                alignment: Alignment.centerLeft,
                child: OutlinedButton.icon(
                  onPressed: _busy || _gettingHint ? null : _hint,
                  icon: const Icon(Icons.lightbulb_outline),
                  label: Text(_gettingHint ? '正在加载…' : '显示下一条提示'),
                ),
              ),
            ErrorText(_hintError),
            const SizedBox(height: 12),
          ],
          TextField(
            controller: _body,
            enabled: !_busy,
            keyboardType: TextInputType.multiline,
            minLines: 8,
            maxLines: 18,
            decoration: const InputDecoration(labelText: '我的复述', alignLabelWithHint: true),
            onChanged: (_) => setState(() {}),
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              OutlinedButton(
                onPressed: _busy || _conflict || !_dirty ? null : _saveDraft,
                child: const Text('保存草稿'),
              ),
              FilledButton(
                onPressed: _busy || _conflict ? null : _continueToAssessment,
                child: const Text('进入自评'),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _AssessmentForm extends StatefulWidget {
  const _AssessmentForm({required this.learning, required this.record, required this.onCompleted});

  final LearningApi learning;
  final Recitation record;
  final ValueChanged<Recitation> onCompleted;

  @override
  State<_AssessmentForm> createState() => _AssessmentFormState();
}

class _AssessmentFormState extends State<_AssessmentForm> {
  late Future<List<KnowledgePoint>> _points;
  final _selected = <String, Assessment>{};
  Map<String, Assessment> _saved = {};
  bool _busy = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _points = _load();
  }

  Future<List<KnowledgePoint>> _load() async {
    final points = await widget.learning.points(widget.record.versionId);
    final assessments = await widget.learning.assessments(widget.record.id);
    if (mounted) {
      _saved = assessments;
      _selected
        ..clear()
        ..addAll(assessments);
    }
    return points;
  }

  Future<void> _persist({required bool complete}) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      if (!mapEquals(_saved, _selected)) {
        await widget.learning.saveAssessments(widget.record.id, _selected);
        _saved = Map.of(_selected);
      }
      if (complete) {
        final record = await widget.learning.complete(widget.record.id);
        if (mounted) widget.onCompleted(record);
      } else if (mounted) {
        notice(context, '自评已保存');
      }
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _leave() async {
    if (_busy) return;
    if (await confirm(
      context,
      title: '离开自评',
      message: '未保存的选择将丢失，你可以从草稿继续自评。',
      action: '离开',
    ) && mounted) {
      Navigator.pop(context);
    }
  }

  @override
  Widget build(BuildContext context) => QueryView(
    future: _points,
    retry: () => setState(() { _points = _load(); }),
    builder: (points) {
      final draft = widget.record.isDraft;
      final count = points.where((point) => _selected.containsKey(point.id)).length;
      final changed = !mapEquals(_saved, _selected);
      return PopScope(
        canPop: !_busy && !changed,
        onPopInvokedWithResult: (popped, _) {
          if (!popped) _leave();
        },
        child: ListView(
          padding: const EdgeInsets.all(16),
          children: [
            Text(
              draft ? '已自评 $count / ${points.length} 项' : '复述已完成',
              style: Theme.of(context).textTheme.headlineSmall,
            ),
            const SizedBox(height: 12),
            ExpansionTile(
              initiallyExpanded: !draft,
              tilePadding: EdgeInsets.zero,
              title: const Text('我的复述'),
              children: [
                Align(
                  alignment: Alignment.centerLeft,
                  child: SelectableText(widget.record.body),
                ),
              ],
            ),
            const SizedBox(height: 8),
            for (final point in points)
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(point.text, style: Theme.of(context).textTheme.titleSmall),
                    const SizedBox(height: 6),
                    if (draft)
                      DropdownButtonFormField<Assessment>(
                        key: ValueKey(point.id),
                        initialValue: _selected[point.id],
                        decoration: const InputDecoration(labelText: '自评结果'),
                        items: [
                          for (final result in Assessment.values)
                            DropdownMenuItem(value: result, child: Text(result.label)),
                        ],
                        onChanged: _busy ? null : (value) => setState(() => _selected[point.id] = value!),
                      )
                    else
                      Text(_selected[point.id]?.label ?? '未自评'),
                  ],
                ),
              ),
            ErrorText(_error),
            if (draft)
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  OutlinedButton(
                    onPressed: _busy || !changed ? null : () => _persist(complete: false),
                    child: const Text('保存自评'),
                  ),
                  FilledButton(
                    onPressed: _busy || points.isEmpty || count != points.length
                        ? null
                        : () => _persist(complete: true),
                    child: const Text('完成复述'),
                  ),
                ],
              ),
          ],
        ),
      );
    },
  );
}
