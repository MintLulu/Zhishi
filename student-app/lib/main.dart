import 'package:flutter/material.dart';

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
      home: const HomeScreen(),
    );
  }
}

class HomeScreen extends StatelessWidget {
  const HomeScreen({super.key});

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('智识有方')),
      body: const Center(
        child: Padding(
          padding: EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(Icons.menu_book_outlined, size: 44),
              SizedBox(height: 16),
              Text('学生端框架已就绪', style: TextStyle(fontSize: 20)),
              SizedBox(height: 8),
              Text('后续接入账号、材料、复述和知识点自评流程。'),
            ],
          ),
        ),
      ),
    );
  }
}
