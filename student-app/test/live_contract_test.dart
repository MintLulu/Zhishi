import 'dart:io';

import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/io_client.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:zhishi_student/api.dart';
import 'package:zhishi_student/learning_api.dart';

class _LiveHttp extends HttpOverrides {}

void main() {
  const endpoint = String.fromEnvironment('ZHISHI_TEST_API_URL');
  const joinCode = String.fromEnvironment('ZHISHI_TEST_JOIN_CODE');
  TestWidgetsFlutterBinding.ensureInitialized();

  test('Flutter client completes F1–F3 against an isolated server', () async {
    SharedPreferences.setMockInitialValues({});
    FlutterSecureStorage.setMockInitialValues({});
    final transport = IOClient(_LiveHttp().createHttpClient(null));
    addTearDown(transport.close);
    final api = Api(baseUrl: Uri.parse(endpoint), client: transport);
    final learning = LearningApi(api);
    final account = 'flutter-live-${DateTime.now().microsecondsSinceEpoch}';
    final user = await api.signIn(
      account: account,
      displayName: 'Flutter 合同验收',
      password: 'FixtureOnly-V3-Dart-27!',
    );
    expect((await api.currentUser()).id, user.id);
    final classroom = await learning.join(joinCode);
    expect((await learning.classrooms()).map((item) => item.id), contains(classroom.id));

    final material = await learning.createMaterial(
      classId: classroom.id,
      title: 'Flutter 实测材料',
      content: '缓存保存可复用的计算结果。',
      visibility: MaterialVisibility.private,
      parseMode: ParseMode.manual,
    );
    final version = await learning.createVersion(
      materialId: material.id,
      title: 'Flutter 实测材料 V2',
      content: '缓存适用于读多写少的场景。',
      parseMode: ParseMode.manual,
    );
    expect((await learning.versions(material.id)).length, 2);
    await learning.savePoints(version, [const PointEdit(null, '缓存适用场景')]);
    await learning.saveKeywords(version, ['读多写少']);
    expect(await learning.keywords(version), ['读多写少']);
    final point = (await learning.points(version)).single;
    final draft = await learning.createDraft(version, RecitationMode.challenge);
    final saved = await learning.saveDraft(draft, '重复查询时可以复用计算结果。');
    expect(saved.revision, draft.revision + 1);
    expect((await learning.drafts(classroom.id)).map((record) => record.id), contains(draft.id));
    await learning.saveAssessments(draft.id, {point.id: Assessment.unsure});
    expect((await learning.complete(draft.id)).state, 'COMPLETED');
    final weak = (await learning.weakPoints(1, classroom.id)).items.single;
    expect(weak.id, point.id);
    expect(weak.result, Assessment.unsure);
    await api.signOut();
    expect(api.hasSession, isFalse);
  }, skip: endpoint.isEmpty || joinCode.isEmpty
      ? 'Requires an isolated QA server via ZHISHI_TEST_API_URL and ZHISHI_TEST_JOIN_CODE.'
      : false);
}
