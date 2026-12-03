import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:zhishi_student/api.dart';
import 'package:zhishi_student/learning_api.dart';
import 'package:zhishi_student/recitation.dart';

http.Response envelope(Object data, [int status = 200, String code = 'OK']) =>
    http.Response(
      jsonEncode({'code': code, 'message': code, 'data': data}),
      status,
      headers: {'content-type': 'application/json; charset=utf-8'},
    );

void main() {
  testWidgets('challenge editor never fetches keywords or knowledge points', (tester) async {
    final requests = <String>[];
    final api = Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient((request) async {
        requests.add(request.url.path);
        return envelope({
          'id': 'draft',
          'versionId': 'version',
          'mode': 'CHALLENGE',
          'state': 'DRAFT',
          'revision': 1,
          'body': '我的原文',
        });
      }),
    );

    await tester.pumpWidget(MaterialApp(home: RecitationPage(
      learning: LearningApi(api),
      recitationId: 'draft',
    )));
    await tester.pumpAndSettle();

    expect(find.text('我的原文'), findsOneWidget);
    expect(find.text('显示下一条提示'), findsNothing);
    expect(requests, ['/api/v1/recitations/draft']);
  });

  testWidgets('revision conflict keeps local edits until the user reloads', (tester) async {
    var revision = 1;
    final api = Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient((request) async {
        if (request.method == 'PATCH') {
          expect(jsonDecode(request.body), {'revision': 1, 'body': '我当前的编辑'});
          revision = 2;
          return envelope({}, 409, 'REVISION_CONFLICT');
        }
        return envelope({
          'id': 'draft',
          'versionId': 'version',
          'mode': 'CHALLENGE',
          'state': 'DRAFT',
          'revision': revision,
          'body': revision == 1 ? '旧正文' : '服务端新正文',
        });
      }),
    );

    await tester.pumpWidget(MaterialApp(home: RecitationPage(
      learning: LearningApi(api),
      recitationId: 'draft',
    )));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField), '我当前的编辑');
    await tester.ensureVisible(find.text('保存草稿'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('保存草稿'));
    await tester.pumpAndSettle();

    expect(find.text('我当前的编辑'), findsOneWidget);
    expect(find.text('重新加载服务器草稿'), findsOneWidget);
  });

  testWidgets('hint mode reveals only one private keyword per request from the student', (tester) async {
    var keywordRequests = 0;
    final api = Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient((request) async {
        if (request.url.path.endsWith('/my-keywords')) {
          keywordRequests++;
          return envelope({'terms': ['局部性', '缓存命中']});
        }
        return envelope({
          'id': 'draft',
          'versionId': 'version',
          'mode': 'HINT',
          'state': 'DRAFT',
          'revision': 1,
          'body': '',
        });
      }),
    );

    await tester.pumpWidget(MaterialApp(home: RecitationPage(
      learning: LearningApi(api),
      recitationId: 'draft',
    )));
    await tester.pumpAndSettle();

    expect(keywordRequests, 0);
    expect(find.text('局部性'), findsNothing);
    await tester.tap(find.text('显示下一条提示'));
    await tester.pumpAndSettle();
    expect(find.text('局部性'), findsOneWidget);
    expect(find.text('缓存命中'), findsNothing);

    await tester.tap(find.text('显示下一条提示'));
    await tester.pumpAndSettle();
    expect(find.text('缓存命中'), findsOneWidget);
    expect(keywordRequests, 1);
  });

  testWidgets('completion requires explicit self-assessment of the version points', (tester) async {
    var completed = false;
    var assessing = false;
    final submitted = <Map<String, dynamic>>[];
    final api = Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient((request) async {
        if (request.url.path.endsWith('/evaluate')) {
          expect(jsonDecode(request.body), {'revision': 1});
          assessing = true;
        }
        if (request.url.path.endsWith('/knowledge-points')) {
          expect(assessing, isTrue);
          return envelope({'items': [
            {'id': 'point', 'pointText': '缓存的作用', 'positionNo': 1, 'origin': 'MANUAL'},
          ]});
        }
        if (request.url.path.endsWith('/assessments')) {
          if (request.method == 'PUT') {
            submitted.addAll((jsonDecode(request.body)['items'] as List)
                .cast<Map<String, dynamic>>());
          }
          return envelope({'items': submitted});
        }
        if (request.url.path.endsWith('/complete')) {
          expect(request.body, isEmpty);
          expect(submitted, [{'knowledgePointId': 'point', 'result': 'MISSED'}]);
          completed = true;
        }
        return envelope({
          'id': 'draft',
          'versionId': 'version',
          'mode': 'CHALLENGE',
          'state': completed ? 'COMPLETED' : 'DRAFT',
          'stage': completed ? 'COMPLETE' : assessing ? 'ASSESS' : 'DRAFT',
          'revision': 1,
          'body': '我的复述',
        });
      }),
    );

    await tester.pumpWidget(MaterialApp(home: RecitationPage(
      learning: LearningApi(api),
      recitationId: 'draft',
    )));
    await tester.pumpAndSettle();
    await tester.tap(find.text('进入自评'));
    await tester.pumpAndSettle();

    final complete = find.widgetWithText(FilledButton, '完成复述');
    expect(tester.widget<FilledButton>(complete).onPressed, isNull);
    expect(completed, isFalse);

    await tester.tap(find.byType(DropdownButtonFormField<Assessment>));
    await tester.pumpAndSettle();
    await tester.tap(find.text('遗漏').last);
    await tester.pumpAndSettle();
    await tester.tap(complete);
    await tester.pumpAndSettle();

    expect(find.text('复述已完成'), findsOneWidget);
    expect(completed, isTrue);
  });
  for (final stage in ['ASSESS', 'COMPLETE']) {
    testWidgets('restores $stage without a body editor or another evaluate request', (tester) async {
      final requests = <String>[];
      final api = Api(
        baseUrl: Uri.parse('https://student.example/api/v1'),
        client: MockClient((request) async {
          requests.add('${request.method} ${request.url.path}');
          if (request.url.path.endsWith('/knowledge-points')) {
            return envelope({'items': [
              {'id': 'point', 'pointText': '缓存的作用', 'positionNo': 1, 'origin': 'MANUAL'},
            ]});
          }
          if (request.url.path.endsWith('/assessments')) {
            return envelope({'items': [
              {'knowledgePointId': 'point', 'result': 'MISSED'},
            ]});
          }
          return envelope({
            'id': 'draft', 'versionId': 'version', 'mode': 'CHALLENGE',
            'state': stage == 'COMPLETE' ? 'COMPLETED' : 'DRAFT',
            'stage': stage, 'revision': 3, 'body': '冻结的正文',
          });
        }),
      );
      Future<void> open() => tester.pumpWidget(MaterialApp(home: RecitationPage(
        learning: LearningApi(api), recitationId: 'draft',
      )));
      await open();
      await tester.pumpAndSettle();
      expect(find.byType(TextField), findsNothing);
      expect(find.text(stage == 'COMPLETE' ? '复述已完成' : '已自评 1 / 1 项'), findsOneWidget);
      await tester.pumpWidget(const SizedBox.shrink());
      await open();
      await tester.pumpAndSettle();
      expect(find.byType(TextField), findsNothing);
      expect(find.text(stage == 'COMPLETE' ? '复述已完成' : '已自评 1 / 1 项'), findsOneWidget);
      expect(requests.where((request) => request.startsWith('PATCH ') || request.endsWith('/evaluate')), isEmpty);
      if (stage == 'COMPLETE') expect(find.text('完成复述'), findsNothing);
    });
  }
  testWidgets('surfaces reload action on 409 revision conflict when entering self-assessment', (tester) async {
    final api = Api(
      baseUrl: Uri.parse('https://student.example/api/v1'),
      client: MockClient((request) async {
        if (request.method == 'POST' && request.url.path.endsWith('/evaluate')) {
          return envelope({}, 409, 'REVISION_CONFLICT');
        }
        return envelope({
          'id': 'draft', 'versionId': 'version', 'mode': 'CHALLENGE',
          'state': 'DRAFT', 'stage': 'DRAFT', 'revision': 1, 'body': '已保存的正文',
        });
      }),
    );
    await tester.pumpWidget(MaterialApp(home: RecitationPage(
      learning: LearningApi(api), recitationId: 'draft',
    )));
    await tester.pumpAndSettle();

    await tester.ensureVisible(find.text('进入自评'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('进入自评'));
    await tester.pumpAndSettle();

    await tester.ensureVisible(find.text('重新加载服务器草稿'));
    await tester.pumpAndSettle();
    expect(find.textContaining('服务器已有更新版本'), findsOneWidget);
    expect(find.text('重新加载服务器草稿'), findsOneWidget);
  });
}
