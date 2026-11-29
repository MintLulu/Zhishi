import 'package:flutter/material.dart';

import 'api.dart';
import 'learning_api.dart';
import 'materials.dart';
import 'recitation.dart';
import 'ui.dart';

class WeakPointsSection extends StatefulWidget {
  const WeakPointsSection({
    super.key,
    required this.learning,
    required this.classes,
    required this.student,
  });

  final LearningApi learning;
  final List<Classroom> classes;
  final Student student;

  @override
  State<WeakPointsSection> createState() => _WeakPointsSectionState();
}

class _WeakPointsSectionState extends State<WeakPointsSection> {
  String? _classId;
  int _page = 1;
  late Future<PageData<WeakPoint>> _points;

  @override
  void initState() {
    super.initState();
    if (widget.classes.isNotEmpty) {
      _classId = widget.classes.first.id;
      _points = widget.learning.weakPoints(1, _classId!);
    }
  }

  void _reload({int? page}) => setState(() {
    _page = page ?? _page;
    _points = widget.learning.weakPoints(_page, _classId!);
  });

  Future<void> _review(WeakPoint point) async {
    await Navigator.push<void>(context, MaterialPageRoute(builder: (_) => MaterialDetailsPage(
      learning: widget.learning,
      student: widget.student,
      materialId: point.materialId,
      initialVersionId: point.versionId,
    )));
    if (mounted) _reload();
  }

  void _lastRecitation(WeakPoint point) => Navigator.push<void>(
    context,
    MaterialPageRoute(builder: (_) => RecitationPage(
      learning: widget.learning,
      recitationId: point.recitationId,
    )),
  );

  @override
  Widget build(BuildContext context) {
    if (widget.classes.isEmpty) {
      return const MessagePanel(
        icon: Icons.flag_outlined,
        message: '加入班级并完成复述后可查看薄弱点。',
      );
    }
    return Column(
    crossAxisAlignment: CrossAxisAlignment.stretch,
    children: [
      Padding(
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
        child: Text('我的薄弱点', style: Theme.of(context).textTheme.titleLarge),
      ),
      ClassFilter(
          classes: widget.classes,
          classId: _classId!,
          onChanged: (id) {
            _classId = id;
            _reload(page: 1);
          },
        ),
      Expanded(child: QueryView(
        future: _points,
        retry: _reload,
        builder: (page) => RefreshIndicator(
          onRefresh: () async {
            _reload();
            try {
              await _points;
            } catch (_) {
              // QueryView displays the request failure and provides a retry.
            }
          },
          child: ListView(
            physics: const AlwaysScrollableScrollPhysics(),
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 16),
            children: [
              if (page.items.isEmpty)
                const Padding(padding: EdgeInsets.all(20), child: Text('当前没有薄弱点。')),
              for (final point in page.items)
                Card(
                  child: Padding(
                    padding: const EdgeInsets.all(14),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(point.text, style: Theme.of(context).textTheme.titleMedium),
                        const SizedBox(height: 4),
                        Text([
                          point.materialTitle,
                          point.result.label,
                          if (point.assessedAt != null) localDate(context, point.assessedAt!),
                        ].join(' · ')),
                        const SizedBox(height: 4),
                        Wrap(
                          spacing: 8,
                          children: [
                            OutlinedButton(onPressed: () => _review(point), child: const Text('复习材料')),
                            TextButton(onPressed: () => _lastRecitation(point), child: const Text('查看上次复述')),
                          ],
                        ),
                      ],
                    ),
                  ),
                ),
              PageControls(page: page, onPage: (number) => _reload(page: number)),
            ],
          ),
        ),
      )),
    ],
  );
  }
}
