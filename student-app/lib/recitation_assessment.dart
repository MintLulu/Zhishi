import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import 'ai_connection.dart';
import 'api.dart';
import 'learning_api.dart';
import 'ui.dart';

class RecitationAssessment extends StatefulWidget {
  const RecitationAssessment({
    super.key,
    required this.learning,
    required this.record,
    required this.onCompleted,
  });

  final LearningApi learning;
  final Recitation record;
  final ValueChanged<Recitation> onCompleted;

  @override
  State<RecitationAssessment> createState() => _RecitationAssessmentState();
}

class _RecitationAssessmentState extends State<RecitationAssessment> {
  late Recitation _record = widget.record;
  late int _revision = _record.revision;
  late Future<List<KnowledgePoint>> _points;
  Map<String, KnowledgePoint> _pointById = {};
  Map<String, Assessment> _saved = {};
  final _selected = <String, Assessment>{};
  final _priorChoices = <String, Assessment>{};
  final _suggestions = <String, AssessmentSuggestion>{};
  final _pointEdits = <String, int>{};
  int _editGeneration = 0;

  final _chatInput = TextEditingController();
  final _chat = <({String student, String assistant, String? detail})>[];
  String? _targetPointId;
  ({String id, Assessment? previous})? _undo;

  bool _busy = false;
  bool _conflict = false;
  bool _preassessing = false;
  bool _chatting = false;
  String? _error;
  String? _preassessmentError;
  String? _chatError;

  bool get _blocked => _busy || _conflict;
  bool get _changed => !mapEquals(_saved, _selected);
  bool get _canUseAi => _record.enhanced && _record.isDraft;

  @override
  void initState() {
    super.initState();
    _points = _load();
  }

  @override
  void dispose() {
    _chatInput.dispose();
    super.dispose();
  }

  Future<List<KnowledgePoint>> _load() async {
    final points = await widget.learning.points(_record.versionId);
    final snapshot = _record.enhanced
        ? await widget.learning.assessmentSnapshot(_record.id)
        : null;
    final items =
        snapshot?.items ?? await widget.learning.assessments(_record.id);
    if (!mounted) return points;
    _pointById = {for (final point in points) point.id: point};
    _revision = snapshot?.revision ?? _record.revision;
    _saved = _versionChoices(items);
    _selected.addAll(_saved);
    if (_canUseAi) _preassess();
    return points;
  }

  Map<String, Assessment> _versionChoices(Map<String, Assessment> choices) => {
        for (final entry in choices.entries)
          if (_pointById.containsKey(entry.key)) entry.key: entry.value,
      };

  void _setChoice(String id, Assessment? value) {
    _pointEdits[id] = ++_editGeneration;
    if (value == null) {
      _selected.remove(id);
    } else {
      _selected[id] = value;
    }
  }

  void _manualChoice(String id, Assessment? value) => setState(() {
        _setChoice(id, value);
        if (_undo?.id == id) _undo = null;
        _priorChoices.remove(id);
      });

  void _markConflict([String message = '自评已在其他设备更新。当前选择已保留，请重新加载后核对。']) {
    setState(() {
      _conflict = true;
      _error = message;
    });
  }

  bool _sameRevision(int revision) =>
      mounted && !_blocked && _revision == revision;

  Future<void> _preassess() async {
    if (_blocked || _preassessing || _pointById.isEmpty) return;
    final revision = _revision;
    final generation = _editGeneration;
    setState(() {
      _preassessing = true;
      _preassessmentError = null;
    });
    try {
      final reply = await widget.learning.preassessment(_record, revision);
      if (!_sameRevision(revision)) return;
      if (reply.revision != revision) {
        _markConflict();
        return;
      }
      if (!reply.available) {
        setState(() => _preassessmentError = _manualAiMessage(reply.message));
        return;
      }
      setState(() {
        for (final suggestion in reply.suggestions) {
          final id = suggestion.pointId;
          if (!_pointById.containsKey(id) || _suggestions.containsKey(id)) {
            continue;
          }
          _suggestions[id] = suggestion;
          if (!_selected.containsKey(id) &&
              (_pointEdits[id] ?? 0) <= generation) {
            _setChoice(id, suggestion.result);
          }
        }
      });
    } catch (error) {
      if (!_sameRevision(revision)) return;
      if (error is ApiException && error.status == 409) {
        _markConflict();
      } else {
        setState(
            () => _preassessmentError = _manualAiMessage(errorText(error)));
      }
    } finally {
      if (mounted) setState(() => _preassessing = false);
    }
  }

  String _manualAiMessage(String? message) {
    final reason = message == null || message.isEmpty ? 'AI 暂时不可用。' : message;
    return '$reason 可继续手选或重试。';
  }

  Future<void> _sendChat() async {
    if (_blocked || _chatting) return;
    final message = _chatInput.text.trim();
    if (message.isEmpty) {
      setState(() => _chatError = '请输入给 AI 的文字。');
      return;
    }
    final revision = _revision;
    final generation = _editGeneration;
    final target = _targetPointId;
    setState(() {
      _chatting = true;
      _chatError = null;
    });
    try {
      final reply = await widget.learning.assessmentChat(
        _record.id,
        revision: revision,
        message: message,
        selections: Map.of(_selected),
        targetPointId: target,
      );
      if (!_sameRevision(revision)) return;
      if (reply.revision != revision) {
        _markConflict();
        return;
      }
      if (_editGeneration != generation) {
        setState(() => _chatError = '选择已更新。请核对后重新发送。');
        return;
      }
      if (!reply.available) {
        setState(() => _chatError = _manualAiMessage(reply.message));
        return;
      }
      _applyChat(message, reply, target);
    } catch (error) {
      if (!_sameRevision(revision)) return;
      if (error is ApiException && error.status == 409) {
        _markConflict();
      } else {
        setState(() => _chatError = _manualAiMessage(errorText(error)));
      }
    } finally {
      if (mounted) setState(() => _chatting = false);
    }
  }

  void _applyChat(String message, AssessmentReply reply, String? target) {
    final point = _pointById[reply.pointId];
    final result = reply.result;
    final change = reply.kind == 'CHANGE';
    if (reply.message.trim().isEmpty ||
        !const {'EXPLAIN', 'CLARIFY', 'KEEP', 'CHANGE'}.contains(reply.kind) ||
        change &&
            (point == null ||
                result == null ||
                (target != null && point.id != target))) {
      setState(() => _chatError = _manualAiMessage('AI 的回复无法使用。'));
      return;
    }
    setState(() {
      String? detail = point?.text;
      if (change && point != null && result != null) {
        final before = _selected[point.id];
        detail = '${point.text}：${before?.label ?? '待评'} → ${result.label}';
        if (before != result) {
          _undo = (id: point.id, previous: before);
          _setChoice(point.id, result);
        }
      }
      _chat.add((student: message, assistant: reply.message, detail: detail));
      if (_chatInput.text.trim() == message) _chatInput.clear();
    });
  }

  void _undoChange() {
    final undo = _undo;
    if (undo == null || _blocked) return;
    setState(() {
      _setChoice(undo.id, undo.previous);
      _undo = null;
    });
    notice(context, '已撤销这次改评');
  }

  Future<bool> _persist({required bool complete}) async {
    if (_blocked) return false;
    setState(() {
      _busy = true;
      _error = null;
      _editGeneration++;
    });
    try {
      if (_changed || (complete && _record.enhanced)) {
        final snapshot = await widget.learning.saveAssessments(
          _record.id,
          Map.of(_selected),
          revision: _record.enhanced ? _revision : null,
        );
        if (!mounted) return false;
        if (snapshot != null) _revision = snapshot.revision;
        _saved = snapshot == null
            ? Map.of(_selected)
            : _versionChoices(snapshot.items);
      }
      if (complete) return await _complete();
      if (mounted) notice(context, '自评已保存');
      return mounted;
    } catch (error) {
      if (mounted) {
        if (_record.enhanced && error is ApiException && error.status == 409) {
          _markConflict();
        } else {
          setState(() => _error = errorText(error));
        }
      }
      return false;
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<bool> _complete() async {
    try {
      final completed = await widget.learning.complete(
        _record.id,
        revision: _record.enhanced ? _revision : null,
      );
      if (mounted) widget.onCompleted(completed);
      return mounted;
    } catch (_) {
      if (!_record.enhanced) rethrow;
      final Recitation current;
      try {
        current = await widget.learning.recitation(_record.id);
      } catch (_) {
        if (mounted) _markConflict('暂时无法确认是否完成。请重新加载自评核对。');
        return false;
      }
      if (!mounted) return false;
      if (!current.isDraft) {
        widget.onCompleted(current);
        return true;
      }
      if (current.stage != 'ASSESS' || current.revision != _revision) {
        _markConflict();
        return false;
      }
      rethrow;
    }
  }

  Future<void> _reloadAssessment() async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      final current = await widget.learning.recitation(_record.id);
      if (!mounted) return;
      if (!current.isDraft || current.canEditBody) {
        widget.onCompleted(current);
        return;
      }
      final snapshot = await widget.learning.assessmentSnapshot(current.id);
      if (!mounted) return;
      setState(() {
        final local = Map.of(_selected);
        final server = _versionChoices(snapshot.items);
        _selected
          ..clear()
          ..addEntries(
              local.entries.where((entry) => !_saved.containsKey(entry.key)))
          ..addAll(server);
        _priorChoices
          ..clear()
          ..addEntries(local.entries
              .where((entry) => _selected[entry.key] != entry.value));
        _record = current;
        _revision = snapshot.revision;
        _saved = server;
        _undo = null;
        _conflict = false;
        _error = null;
        _chatError = null;
        _preassessmentError = null;
      });
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _leave() async {
    if (_busy) return;
    final choice = await confirmUnsavedExit(
      context,
      title: '离开自评',
      message: '还有未保存的选择。',
      canSave: !_conflict,
    );
    if (!mounted || choice == null) return;
    if (choice == UnsavedExit.save && !await _persist(complete: false)) return;
    if (mounted) Navigator.pop(context);
  }

  Widget _bodySection(String title, String text) => ExpansionTile(
        initiallyExpanded: !_record.isDraft || _record.isTwoStageChallenge,
        tilePadding: EdgeInsets.zero,
        title: Text(title),
        children: [
          Align(
            alignment: Alignment.centerLeft,
            child: SelectableText(
              text.isEmpty ? '未填写' : text,
              maxLines: _record.enhanced ? 8 : null,
            ),
          ),
        ],
      );

  Widget _pointCard(KnowledgePoint point) {
    final suggestion = _suggestions[point.id];
    final prior = _priorChoices[point.id];
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(point.text, style: Theme.of(context).textTheme.titleSmall),
          const SizedBox(height: 6),
          if (suggestion != null) ...[
            Text(
                'AI 建议 ${suggestion.result.label} · ${suggestion.sourceLabel}'),
            Text(suggestion.reason),
            if (suggestion.quote.isNotEmpty)
              SelectableText('“${suggestion.quote}”'),
            const SizedBox(height: 6),
          ],
          if (_record.isDraft)
            DropdownButtonFormField<Assessment>(
              key: ValueKey(point.id),
              initialValue: _selected[point.id],
              decoration: InputDecoration(
                  labelText: _record.enhanced ? '当前选择' : '自评结果'),
              hint: _record.enhanced ? const Text('待评') : null,
              items: [
                for (final result in Assessment.values)
                  DropdownMenuItem(value: result, child: Text(result.label)),
              ],
              onChanged:
                  _busy ? null : (value) => _manualChoice(point.id, value),
            )
          else
            Text(_selected[point.id]?.label ?? '未自评'),
          if (prior != null) Text('重新加载前的选择：${prior.label}'),
        ],
      ),
    );
  }

  Widget _chatPanel(List<KnowledgePoint> points) => Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          const SizedBox(height: 16),
          Text('请 AI 解释或改评', style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: 8),
          for (final line in _chat)
            Padding(
              padding: const EdgeInsets.only(bottom: 8),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text('你：${line.student}'),
                  Text('AI 对话：${line.assistant}'),
                  if (line.detail != null) Text(line.detail!),
                ],
              ),
            ),
          if (_undo != null)
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton(
                onPressed: _blocked ? null : _undoChange,
                child: const Text('撤销改评'),
              ),
            ),
          DropdownButtonFormField<String>(
            initialValue: _targetPointId,
            isExpanded: true,
            decoration: const InputDecoration(labelText: '选择知识点（可选）'),
            items: [
              const DropdownMenuItem(child: Text('自动识别')),
              for (final point in points)
                DropdownMenuItem(
                  value: point.id,
                  child: Text(point.text,
                      maxLines: 1, overflow: TextOverflow.ellipsis),
                ),
            ],
            onChanged: _blocked || _chatting
                ? null
                : (value) => setState(() => _targetPointId = value),
          ),
          const SizedBox(height: 8),
          TextField(
            controller: _chatInput,
            enabled: !_blocked && !_chatting,
            keyboardType: TextInputType.multiline,
            minLines: 2,
            maxLines: 5,
            decoration: const InputDecoration(
                labelText: '给 AI 的文字', alignLabelWithHint: true),
          ),
          ErrorText(_chatError),
          Align(
            alignment: Alignment.centerLeft,
            child: OutlinedButton(
              onPressed: _blocked || _chatting ? null : _sendChat,
              child: Text(_chatting ? '正在等待 AI…' : '发送'),
            ),
          ),
        ],
      );

  @override
  Widget build(BuildContext context) => QueryView(
        future: _points,
        retry: () => setState(() => _points = _load()),
        builder: (points) {
          final draft = _record.isDraft;
          final count =
              points.where((point) => _selected.containsKey(point.id)).length;
          return PopScope(
            canPop: !_busy && !_changed,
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
                ErrorText(_error),
                if (_conflict)
                  Align(
                    alignment: Alignment.centerLeft,
                    child: TextButton(
                      onPressed: _busy ? null : _reloadAssessment,
                      child: const Text('重新加载自评'),
                    ),
                  ),
                const SizedBox(height: 12),
                if (_record.isTwoStageChallenge) ...[
                  _bodySection('独立复述', _record.body),
                  _bodySection('后续补充', _record.supplementBody),
                ] else
                  _bodySection(
                    !_record.enhanced &&
                            _record.mode == RecitationMode.challenge
                        ? '历史复述'
                        : '我的复述',
                    _record.body,
                  ),
                const SizedBox(height: 8),
                if (_canUseAi && _preassessing) const Text('正在获取 AI 预评…'),
                ErrorText(_preassessmentError),
                if (_canUseAi && (_preassessmentError != null || _chatError != null))
                  Align(
                    alignment: Alignment.centerLeft,
                    child: TextButton(
                      onPressed: () => Navigator.of(context).push<void>(
                        MaterialPageRoute(
                          builder: (_) => AiConnectionPage(learning: widget.learning),
                        ),
                      ),
                      child: const Text('设置 AI 连接'),
                    ),
                  ),
                if (_canUseAi &&
                    !_preassessing &&
                    _suggestions.length < points.length)
                  Align(
                    alignment: Alignment.centerLeft,
                    child: TextButton(
                      onPressed: _blocked ? null : _preassess,
                      child: const Text('重试 AI 预评'),
                    ),
                  ),
                for (final point in points) _pointCard(point),
                if (draft)
                  Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: [
                      OutlinedButton(
                        onPressed: _blocked || !_changed
                            ? null
                            : () => _persist(complete: false),
                        child: const Text('保存自评'),
                      ),
                      FilledButton(
                        onPressed:
                            _blocked || points.isEmpty || count != points.length
                                ? null
                                : () => _persist(complete: true),
                        child: Text(_record.enhanced ? '确认全部并完成' : '完成复述'),
                      ),
                    ],
                  ),
                if (_canUseAi && points.isNotEmpty) _chatPanel(points),
              ],
            ),
          );
        },
      );
}
