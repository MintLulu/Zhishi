import 'package:flutter/material.dart';

import 'api.dart';
import 'learning_api.dart';

class QueryView<T> extends StatelessWidget {
  const QueryView({super.key, required this.future, required this.retry, required this.builder});

  final Future<T> future;
  final VoidCallback retry;
  final Widget Function(T result) builder;

  @override
  Widget build(BuildContext context) => FutureBuilder<T>(
    future: future,
    builder: (context, snapshot) {
      if (snapshot.connectionState != ConnectionState.done) {
        return const Center(child: CircularProgressIndicator());
      }
      if (snapshot.hasError) {
        return MessagePanel(
          icon: Icons.cloud_off_outlined,
          message: errorText(snapshot.error!),
          action: TextButton(onPressed: retry, child: const Text('重试')),
        );
      }
      return builder(snapshot.data as T);
    },
  );
}

class MessagePanel extends StatelessWidget {
  const MessagePanel({super.key, required this.icon, required this.message, this.action});

  final IconData icon;
  final String message;
  final Widget? action;

  @override
  Widget build(BuildContext context) => Center(
    child: Padding(
      padding: const EdgeInsets.all(24),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 36, color: Theme.of(context).colorScheme.primary),
          const SizedBox(height: 12),
          Text(message, textAlign: TextAlign.center),
          if (action != null) action!,
        ],
      ),
    ),
  );
}

class ErrorText extends StatelessWidget {
  const ErrorText(this.message, {super.key});

  final String? message;

  @override
  Widget build(BuildContext context) => message == null
      ? const SizedBox.shrink()
      : Padding(
          padding: const EdgeInsets.symmetric(vertical: 8),
          child: Text(message!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
        );
}

class ClassFilter extends StatelessWidget {
  const ClassFilter({
    super.key,
    required this.classes,
    required this.classId,
    required this.onChanged,
  });

  final List<Classroom> classes;
  final String classId;
  final ValueChanged<String> onChanged;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
    child: Row(
      children: [
        const Text('班级'),
        const SizedBox(width: 12),
        Expanded(
          child: DropdownButton<String>(
            isExpanded: true,
            value: classId,
            items: [
              for (final classroom in classes)
                DropdownMenuItem(
                  value: classroom.id,
                  child: Text(classroom.name, overflow: TextOverflow.ellipsis),
                ),
            ],
            onChanged: (value) {
              if (value != null) onChanged(value);
            },
          ),
        ),
      ],
    ),
  );
}

class PageControls extends StatelessWidget {
  const PageControls({super.key, required this.page, required this.onPage});

  final PageData<Object> page;
  final ValueChanged<int> onPage;

  @override
  Widget build(BuildContext context) {
    if (page.page == 1 && !page.hasNextPage) return const SizedBox.shrink();
    return Row(
      mainAxisAlignment: MainAxisAlignment.center,
      children: [
        IconButton(
          tooltip: '上一页',
          onPressed: page.page > 1 ? () => onPage(page.page - 1) : null,
          icon: const Icon(Icons.chevron_left),
        ),
        Text('第 ${page.page} 页'),
        IconButton(
          tooltip: '下一页',
          onPressed: page.hasNextPage ? () => onPage(page.page + 1) : null,
          icon: const Icon(Icons.chevron_right),
        ),
      ],
    );
  }
}

String localDate(BuildContext context, DateTime date) {
  final local = date.toLocal();
  final labels = MaterialLocalizations.of(context);
  return '${local.year}年${local.month}月${local.day}日 '
      '${labels.formatTimeOfDay(TimeOfDay.fromDateTime(local), alwaysUse24HourFormat: true)}';
}

void notice(BuildContext context, String text) =>
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(text)));

Future<bool> confirm(BuildContext context, {
  required String title,
  required String message,
  required String action,
}) async => (await showDialog<bool>(
  context: context,
  builder: (context) => AlertDialog(
    title: Text(title),
    content: Text(message),
    actions: [
      TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('取消')),
      FilledButton(onPressed: () => Navigator.pop(context, true), child: Text(action)),
    ],
  ),
)) ?? false;

enum UnsavedExit { discard, save }

Future<UnsavedExit?> confirmUnsavedExit(
  BuildContext context, {
  required String title,
  required String message,
  required bool canSave,
}) => showDialog<UnsavedExit>(
  context: context,
  builder: (context) => AlertDialog(
    title: Text(title),
    content: Text(message),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: const Text('继续编辑'),
      ),
      TextButton(
        onPressed: () => Navigator.pop(context, UnsavedExit.discard),
        child: const Text('不保存并离开'),
      ),
      FilledButton(
        onPressed: canSave ? () => Navigator.pop(context, UnsavedExit.save) : null,
        child: const Text('保存并离开'),
      ),
    ],
  ),
);
