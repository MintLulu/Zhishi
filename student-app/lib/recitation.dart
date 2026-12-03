import 'package:flutter/material.dart';

import 'api.dart';
import 'learning_api.dart';
import 'recitation_assessment.dart';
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
                          draft.displayMode,
                          '版本 ${draft.version}',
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
          : RecitationAssessment(learning: widget.learning, record: record, onCompleted: _onCompleted),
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

typedef _SealAttempt = ({
  Recitation before,
  String text,
  bool skipFirst,
  int editGeneration,
});

class _DraftEditorState extends State<_DraftEditor> {
  // Match Java Character.isWhitespace, including its exclusions for non-breaking spaces.
  static final _javaWhitespace = RegExp(
    r'[\u0009-\u000D\u001C-\u0020\u1680\u2000-\u2006\u2008-\u200A\u2028\u2029\u205F\u3000]',
  );

  static String _stripLikeServer(String text) {
    var start = 0;
    var end = text.length;
    while (start < end && _javaWhitespace.matchAsPrefix(text, start) != null) {
      start++;
    }
    while (end > start && _javaWhitespace.matchAsPrefix(text, end - 1) != null) {
      end--;
    }
    return text.substring(start, end);
  }

  late Recitation _draft = widget.draft;
  late final TextEditingController _body = TextEditingController(text: _draft.editableBody);
  List<String>? _hints;
  int _revealed = 0;
  bool _gettingHint = false;
  bool _busy = false;
  bool _conflict = false;
  String? _error;
  String? _hintError;

  _SealAttempt? _unconfirmedSeal;
  int _editGeneration = 0;

  bool get _dirty => _body.text != _draft.editableBody;
  bool get _draftWriteAllowed => !_conflict && _unconfirmedSeal == null;

  @override
  void initState() {
    super.initState();
    if (_draft.isSupplement) _loadChallengeKeywords();
  }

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

  Future<void> _loadChallengeKeywords() async {
    if (_gettingHint || !_draft.isSupplement) return;
    setState(() {
      _gettingHint = true;
      _hintError = null;
    });
    try {
      final terms = await widget.learning.challengeKeywords(_draft.id);
      if (mounted) setState(() => _hints = terms);
    } catch (error) {
      if (mounted) setState(() => _hintError = '关键词加载失败。可重试或继续复述。${errorText(error)}');
    } finally {
      if (mounted) setState(() => _gettingHint = false);
    }
  }

  void _showDraftError(Object error) {
    if (!mounted) return;
    setState(() {
      _conflict = error is ApiException && error.status == 409;
      _error = _conflict
          ? '服务器已有更新版本。你的编辑仍在下方，可先复制，或重新加载服务器草稿。'
          : errorText(error);
    });
  }

  Future<bool> _save() async {
    if (!_draftWriteAllowed) return false;
    if (!_dirty) return true;
    final text = _body.text;
    try {
      final saved = await widget.learning.saveDraft(_draft, text);
      if (!mounted) return false;
      setState(() {
        _draft = saved;
        if (_body.text == text && text != saved.editableBody) {
          _body.text = saved.editableBody;
        }
        if (_dirty) _error = '正文有新的编辑，请再保存一次。';
      });
      return !_dirty;
    } catch (error) {
      _showDraftError(error);
      return false;
    }
  }

  void _showSealedFirst(Recitation sealed) {
    if (!mounted) return;
    setState(() {
      _unconfirmedSeal = null;
      _draft = sealed;
      _body.text = sealed.editableBody;
    });
    _loadChallengeKeywords();
  }

  Future<void> _readBackSeal(_SealAttempt attempt) async {
    final before = attempt.before;
    Recitation? current;
    try {
      current = await widget.learning.recitation(before.id);
    } catch (_) {
      // A failed lookup can't establish whether the write succeeded.
    }
    if (!mounted) return;
    if (current == null ||
        current.id != before.id ||
        current.versionId != before.versionId ||
        !current.isTwoStageChallenge ||
        !const {'DRAFT', 'SUPPLEMENT', 'ASSESS', 'COMPLETE'}.contains(current.stage) ||
        current.revision < before.revision) {
      setState(() => _error = '暂时无法确认首轮是否已封存。请联网后核对封存状态。');
      return;
    }

    final edited = _editGeneration != attempt.editGeneration || _body.text != attempt.text;
    final submitted = attempt.skipFirst ? '' : _stripLikeServer(attempt.text);
    if (!edited &&
        current.isSupplement &&
        current.canEditBody &&
        current.revision > before.revision &&
        current.body == submitted) {
      _showSealedFirst(current);
      return;
    }

    _unconfirmedSeal = null;
    if (current.isIndependent &&
        current.canEditBody &&
        current.revision == before.revision &&
        current.body == before.body) {
      setState(() => _error = '服务器尚未封存首轮，可以重新提交。');
    } else {
      _showDraftError(ApiException(409, 'REVISION_CONFLICT', '服务器已有更新版本。'));
    }
  }

  Future<void> _checkSealStatus() async {
    final attempt = _unconfirmedSeal;
    if (_busy || attempt == null) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await _readBackSeal(attempt);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _sealFirst({required bool skipFirst}) async {
    if (_busy || !_draftWriteAllowed) return;
    final text = _body.text;
    if (skipFirst != text.trim().isEmpty) return;
    final attempt = (before: _draft, text: text, skipFirst: skipFirst, editGeneration: _editGeneration);
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final sealed = await widget.learning.sealFirst(
        attempt.before, skipFirst ? '' : text, skipFirst: skipFirst,
      );
      _showSealedFirst(sealed);
    } on ApiException catch (error) {
      if (!mounted) return;
      if (error.status == 0 && (error.code == 'OFFLINE' || error.code == 'TIMEOUT')) {
        _unconfirmedSeal = attempt;
        await _readBackSeal(attempt);
      } else {
        _showDraftError(error);
      }
    } catch (error) {
      _showDraftError(error);
    } finally {
      if (mounted) setState(() => _busy = false);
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
      final enteredSupplement = !_draft.isSupplement && current.isSupplement;
      setState(() {
        _draft = current;
        _body.text = current.editableBody;
        _conflict = false;
      });
      if (enteredSupplement) _loadChallengeKeywords();
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _continueToAssessment() async {
    if (_busy) return;
    final hasIndependent = _draft.isSupplement && _draft.body.trim().isNotEmpty;
    if (_body.text.trim().isEmpty && !hasIndependent) {
      setState(() => _error = _draft.isSupplement ? '请至少填写一段复述。' : '请先写下你的复述。');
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
      _showDraftError(error);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _leave() async {
    if (_busy) return;
    final choice = await confirmUnsavedExit(
      context,
      title: '离开复述',
      message: '还有未保存的编辑。',
      canSave: _draftWriteAllowed,
    );
    if (!mounted || choice == null) return;
    if (choice == UnsavedExit.save) {
      setState(() => _busy = true);
      final saved = await _save();
      if (!mounted) return;
      setState(() => _busy = false);
      if (!saved) return;
    }
    Navigator.pop(context);
  }

  @override
  Widget build(BuildContext context) {
    final hints = _hints;
    return PopScope(
      canPop: !_busy && !_dirty,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) _leave();
      },
      child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          Text(_draft.title, style: Theme.of(context).textTheme.headlineSmall),
          const SizedBox(height: 12),
          ErrorText(_error),
          if (_unconfirmedSeal != null)
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton.icon(
                onPressed: _busy ? null : _checkSealStatus,
                icon: const Icon(Icons.refresh),
                label: const Text('核对封存状态'),
              ),
            ),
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
          if (_draft.isSupplement) ...[
            Text('独立复述', style: Theme.of(context).textTheme.titleMedium),
            SelectableText(_draft.body.isEmpty ? '首轮未填写' : _draft.body),
            const SizedBox(height: 12),
            if (_gettingHint) const Text('正在加载关键词…'),
            if (hints != null && hints.isEmpty) const Text('此版本还没有个人关键词。'),
            if (hints != null && hints.isNotEmpty)
              Wrap(spacing: 6, children: [for (final term in hints) Chip(label: Text(term))]),
            if (_hintError != null) ...[
              ErrorText(_hintError),
              Align(
                alignment: Alignment.centerLeft,
                child: TextButton(onPressed: _loadChallengeKeywords, child: const Text('重试加载关键词')),
              ),
            ],
            const SizedBox(height: 12),
          ],
          TextField(
            controller: _body,
            enabled: !_busy,
            keyboardType: TextInputType.multiline,
            minLines: 8,
            maxLines: 18,
            decoration: InputDecoration(
              labelText: _draft.isIndependent ? '独立复述' : _draft.isSupplement ? '后续补充' : '我的复述',
              alignLabelWithHint: true,
            ),
            onChanged: (_) => setState(() => _editGeneration++),
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              OutlinedButton(
                onPressed: _busy || !_draftWriteAllowed || !_dirty ? null : _saveDraft,
                child: const Text('保存草稿'),
              ),
              if (_draft.isIndependent) ...[
                FilledButton(
                  onPressed: _busy || !_draftWriteAllowed || _body.text.trim().isEmpty
                      ? null : () => _sealFirst(skipFirst: false),
                  child: const Text('完成首轮，看提示'),
                ),
                OutlinedButton(
                  onPressed: _busy || !_draftWriteAllowed || _body.text.trim().isNotEmpty
                      ? null : () => _sealFirst(skipFirst: true),
                  child: const Text('暂时想不起来，看提示'),
                ),
              ] else
                FilledButton(
                  onPressed: _busy || !_draftWriteAllowed ? null : _continueToAssessment,
                  child: Text(_draft.isSupplement && _body.text.trim().isEmpty && _draft.body.trim().isNotEmpty
                      ? '跳过补充，进入自评' : '进入自评'),
                ),
            ],
          ),
        ],
      ),
    );
  }
}
