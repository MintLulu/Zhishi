import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';

import 'api.dart';
import 'learning_api.dart';
import 'ui.dart';

String newStudyId() {
  final bytes = List<int>.generate(16, (_) => Random.secure().nextInt(256));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  String hex(int i) => bytes[i].toRadixString(16).padLeft(2, '0');
  return '${hex(0)}${hex(1)}${hex(2)}${hex(3)}-${hex(4)}${hex(5)}-${hex(6)}${hex(7)}-'
      '${hex(8)}${hex(9)}-${hex(10)}${hex(11)}${hex(12)}${hex(13)}${hex(14)}${hex(15)}';
}

class StudySection extends StatefulWidget {
  const StudySection({super.key, required this.learning});
  final LearningApi learning;

  @override
  State<StudySection> createState() => _StudySectionState();
}

class _StudySectionState extends State<StudySection> with WidgetsBindingObserver {
  final _goal = TextEditingController(text: '25');
  final _summary = TextEditingController();
  Json? _study;
  Timer? _ticker;
  bool _busy = false;
  String? _error;

  int get _seq => (_study?['seq'] as num?)?.toInt() ?? 0;
  String get _state => '${_study?['state'] ?? ''}';
  bool get _running => _state == 'RUNNING';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _restore();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _ticker?.cancel();
    _goal.dispose();
    _summary.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState next) {
    if (next == AppLifecycleState.resumed) return;
    if (_running) unawaited(_event('INTERRUPT', reason: '切到后台'));
  }

  void _armClock() {
    _ticker?.cancel();
    if (!_running) return;
    final lease = (_study?['studyLeaseMs'] as num?)?.toInt() ?? 6000;
    final interval = Duration(milliseconds: max(1000, min(2000, lease ~/ 3)));
    _ticker = Timer.periodic(interval, (_) {
      if (_running) unawaited(_event('TICK'));
    });
  }

  Future<void> _restore() async {
    try {
      final rows = await widget.learning.studies();
      Json? active;
      for (final row in rows) {
        if (const {'RUNNING', 'PAUSED', 'INTERRUPTED'}.contains('${row['state']}')) {
          active = row;
          break;
        }
      }
      if (!mounted) return;
      setState(() => _study = active);
      if (active != null && '${active['state']}' == 'RUNNING') {
        await _event('INTERRUPT', reason: '重新打开学习页面');
      } else {
        _armClock();
      }
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    }
  }

  Future<void> _start() async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final minutes = int.tryParse(_goal.text.trim()) ?? 25;
      final data = await widget.learning.createStudy(
        id: newStudyId(),
        goal: minutes.clamp(1, 240),
      );
      if (!mounted) return;
      setState(() => _study = data);
      _armClock();
    } catch (error) {
      if (mounted) setState(() => _error = errorText(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _event(String action, {String? reason, String? summary}) async {
    final study = _study;
    if (study == null || _busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final data = await widget.learning.studyEvent(
        '${study['id']}',
        action: action,
        seq: _seq + 1,
        reason: reason,
        summary: summary,
      );
      if (!mounted) return;
      setState(() => _study = data);
      _armClock();
    } catch (error) {
      if (mounted) {
        setState(() => _error = errorText(error));
        _ticker?.cancel();
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _resume() async {
    final ok = await confirm(
      context,
      title: '继续自习？',
      message: '暂停和切到后台的时间不会补上，确认后才重新计时。',
      action: '确认继续',
    );
    if (ok) await _event('RESUME', reason: '学生确认继续');
  }

  Future<void> _end() async {
    final note = _summary.text.trim();
    if (note.isEmpty) {
      setState(() => _error = '结束前请写一句总结');
      return;
    }
    await _event('END', summary: note);
  }

  String get _clock {
    final ms = (_study?['confirmedMs'] as num?)?.toInt() ?? 0;
    final total = ms ~/ 1000;
    final m = (total ~/ 60).toString().padLeft(2, '0');
    final s = (total % 60).toString().padLeft(2, '0');
    return '$m:$s';
  }

  @override
  Widget build(BuildContext context) {
    return ListView(
      padding: const EdgeInsets.all(24),
      children: [
        const Text('切到后台或暂停都不计时，也不会把离开的时间补回来。恢复要你点确认。'),
        const SizedBox(height: 16),
        if (_study == null) ...[
          TextField(
            controller: _goal,
            enabled: !_busy,
            keyboardType: TextInputType.number,
            decoration: const InputDecoration(labelText: '目标分钟'),
          ),
          const SizedBox(height: 12),
          FilledButton(onPressed: _busy ? null : _start, child: const Text('开始自习')),
        ] else ...[
          Text(_clock, style: const TextStyle(fontSize: 48, fontWeight: FontWeight.w600)),
          Text('状态 $_state · 目标 ${_study!['goal']} 分钟'),
          const SizedBox(height: 12),
          if (_running)
            FilledButton(onPressed: _busy ? null : () => _event('PAUSE'), child: const Text('暂停')),
          if (_state == 'PAUSED' || _state == 'INTERRUPTED')
            FilledButton(onPressed: _busy ? null : _resume, child: const Text('确认继续')),
          const SizedBox(height: 12),
          TextField(
            controller: _summary,
            enabled: !_busy,
            decoration: const InputDecoration(labelText: '结束总结'),
          ),
          const SizedBox(height: 8),
          OutlinedButton(onPressed: _busy ? null : _end, child: const Text('结束自习')),
          if (_state == 'ENDED')
            TextButton(
              onPressed: _busy ? null : () => setState(() => _study = null),
              child: const Text('再开一场'),
            ),
        ],
        ErrorText(_error),
      ],
    );
  }
}
