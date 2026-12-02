import 'api.dart';

enum MaterialVisibility {
  private('OWNER_AND_TEACHERS', '仅自己与本班教师'),
  classwide('CLASS', '本班成员');

  const MaterialVisibility(this.wire, this.label);
  final String wire;
  final String label;

  static MaterialVisibility fromWire(Object? value) =>
      value == classwide.wire ? classwide : private;
}

enum ParseMode {
  manual('MANUAL', '手动设置知识点'),
  automatic('AUTO', '自动提取知识点');

  const ParseMode(this.wire, this.label);
  final String wire;
  final String label;
}

enum RecitationMode {
  hint('HINT', '提示复述'),
  challenge('CHALLENGE', '挑战复述');

  const RecitationMode(this.wire, this.label);
  final String wire;
  final String label;

  static RecitationMode fromWire(Object? value) =>
      values.firstWhere((mode) => mode.wire == value);
}

enum Assessment {
  mastered('MASTERED', '已掌握'),
  unsure('UNSURE', '不确定'),
  missed('MISSED', '遗漏');

  const Assessment(this.wire, this.label);
  final String wire;
  final String label;

  static Assessment fromWire(Object? value) =>
      values.firstWhere((result) => result.wire == value);
}

class Classroom {
  Classroom.fromMembership(Json json)
    : id = (json['class'] as Json)['id'] as String,
      name = (json['class'] as Json)['name'] as String;

  final String id;
  final String name;
}

class MaterialInfo {
  MaterialInfo.fromJson(Json json)
    : id = json['id'] as String,
      classId = json['classId'] as String,
      title = json['title'] as String,
      ownerId = json['ownerId'] as String?,
      owner = json['ownerDisplayName'] as String?,
      source = json['sourceType'] == 'TEACHER_CLASS' ? '教师材料' : '学生材料',
      currentVersionId = json['currentVersionId'] as String,
      visibility = MaterialVisibility.fromWire(json['visibility']);

  final String id;
  final String classId;
  final String title;
  final String? ownerId;
  final String? owner;
  final String source;
  final String currentVersionId;
  final MaterialVisibility visibility;
}

class MaterialVersion {
  MaterialVersion.fromJson(Json json)
    : id = (json['versionId'] ?? json['id']) as String,
      number = json['versionNo'] as int,
      title = json['title'] as String,
      content = json['content'] as String?,
      status = json['parseStatus'] as String,
      createdAt = _serverTime(json['created'] ?? json['createdAt']);

  final String id;
  final int number;
  final String title;
  final String? content;
  final String status;
  final DateTime? createdAt;

  String get statusLabel => switch (status) {
    'AWAITING_POINTS' => '待添加知识点',
    'PROCESSING' => '正在提取知识点',
    'AWAITING_CONFIRMATION' => '待确认知识点',
    'PROCESSING_FAILED' => '自动提取失败',
    'READY' => '可开始复述',
    _ => '状态未知',
  };
}

class KnowledgePoint {
  KnowledgePoint.fromJson(Json json)
    : id = json['id'] as String,
      text = json['pointText'] as String,
      origin = json['origin'] as String;

  final String id;
  final String text;
  final String origin;
}

class PointEdit {
  const PointEdit(this.id, this.text);
  final String? id;
  final String text;

  Json requestData(int number) => {
    if (id != null) 'id': id,
    'pointText': text,
    'positionNo': number,
  };
}

class Recitation {
  Recitation.fromJson(Json json)
    : id = json['id'] as String,
      versionId = json['versionId'] as String,
      mode = RecitationMode.fromWire(json['mode']),
      state = json['state'] as String,
      stage = json['stage'] as String? ?? (json['state'] == 'ASSESS' ? 'ASSESS' : json['state'] == 'COMPLETE' || json['state'] == 'COMPLETED' ? 'COMPLETE' : 'DRAFT'),
      revision = json['revision'] as int,
      body = json['body'] as String;

  final String id;
  final String versionId;
  final RecitationMode mode;
  final String state;
  final String stage;
  final int revision;
  final String body;

  bool get isDraft => state == 'DRAFT' || state == 'ASSESS';
  bool get canEditBody => isDraft && stage == 'DRAFT';
}

class RecitationSummary {
  RecitationSummary.fromJson(Json json)
    : id = json['id'] as String,
      title = json['title'] as String,
      version = json['version'] as int,
      mode = RecitationMode.fromWire(json['mode']),
      state = json['state'] as String,
      updatedAt = _serverTime(json['updated']);

  final String id;
  final String title;
  final int version;
  final RecitationMode mode;
  final String state;
  final DateTime? updatedAt;

  bool get isDraft => state == 'DRAFT' || state == 'ASSESS';
}

DateTime? _serverTime(Object? value) => switch (value) {
  String raw => DateTime.tryParse(raw),
  num raw => DateTime.fromMillisecondsSinceEpoch(raw.toInt(), isUtc: true),
  _ => null,
};

class WeakPoint {
  WeakPoint.fromJson(Json json)
    : id = json['knowledgePointId'] as String,
      text = json['pointText'] as String,
      materialId = json['materialId'] as String,
      materialTitle = json['materialTitle'] as String,
      versionId = json['versionId'] as String,
      result = Assessment.fromWire(json['latestResult']),
      assessedAt = _serverTime(json['lastAssessedAt']),
      recitationId = json['lastRecitationId'] as String;

  final String id;
  final String text;
  final String materialId;
  final String materialTitle;
  final String versionId;
  final Assessment result;
  final DateTime? assessedAt;
  final String recitationId;
}

class PageData<T> {
  PageData.fromJson(Json json, T Function(Json) parse)
    : items = _objects(json).map(parse).toList(),
      page = json['page'] as int,
      size = json['size'] as int,
      total = json['total'] as int;

  final List<T> items;
  final int page;
  final int size;
  final int total;

  bool get hasNextPage => page * size < total;
}

List<Json> _objects(Object? data) {
  final items = data is Json ? data['items'] as List : data as List;
  return items.cast<Json>();
}

class LearningApi {
  const LearningApi(this._api);
  final Api _api;

  Future<List<Classroom>> classrooms() async =>
      _objects(await _api.call('/classes/mine')).map(Classroom.fromMembership).toList();

  Future<Classroom> join(String code) async => Classroom.fromMembership(
    await _api.call('/classes/join', method: 'POST', body: {'joinCode': code}) as Json,
  );

  Future<PageData<MaterialInfo>> materials(int page, String classId) async =>
      PageData.fromJson(
        await _api.call('/materials', query: _pageQuery(page, classId)) as Json,
        MaterialInfo.fromJson,
      );

  Future<MaterialInfo> material(String id) async =>
      MaterialInfo.fromJson(await _api.call('/materials/$id') as Json);

  Future<MaterialInfo> createMaterial({
    required String classId,
    required String title,
    required String content,
    required MaterialVisibility visibility,
    required ParseMode parseMode,
  }) async => MaterialInfo.fromJson(await _api.call(
    '/materials',
    method: 'POST',
    body: {
      'classId': classId,
      'sourceType': 'STUDENT_PERSONAL',
      'visibility': visibility.wire,
      'title': title,
      'content': content,
      'parseMode': parseMode.wire,
    },
  ) as Json);

  Future<void> updateMaterialVisibility(String materialId, MaterialVisibility visibility) async {
    await _api.call('/materials/$materialId', method: 'PATCH', body: {'visibility': visibility.wire});
  }

  Future<List<MaterialVersion>> versions(String materialId) async =>
      _objects(await _api.call('/materials/$materialId/versions'))
          .map(MaterialVersion.fromJson).toList();

  Future<String> createVersion({
    required String materialId,
    required String title,
    required String content,
    required ParseMode parseMode,
  }) async {
    final response = await _api.call(
      '/materials/$materialId/versions',
      method: 'POST',
      body: {'title': title, 'content': content, 'parseMode': parseMode.wire},
    ) as Json;
    return (response['versionId'] ?? response['id']) as String;
  }

  Future<MaterialVersion> version(String id) async =>
      MaterialVersion.fromJson(await _api.call('/material-versions/$id') as Json);

  Future<List<KnowledgePoint>> points(String versionId) async =>
      _objects(await _api.call('/material-versions/$versionId/knowledge-points'))
          .map(KnowledgePoint.fromJson).toList();

  Future<void> savePoints(String versionId, List<PointEdit> edits) async {
    await _api.call(
      '/material-versions/$versionId/knowledge-points',
      method: 'PUT',
      body: {
        'items': [for (var i = 0; i < edits.length; i++) edits[i].requestData(i + 1)],
      },
    );
  }

  Future<List<String>> keywords(String versionId) async {
    final data = await _api.call('/material-versions/$versionId/my-keywords') as Json;
    return (data['terms'] as List).cast<String>();
  }

  Future<void> saveKeywords(String versionId, List<String> terms) async {
    await _api.call('/material-versions/$versionId/my-keywords', method: 'PUT', body: {'terms': terms});
  }

  Future<Recitation> createDraft(String versionId, RecitationMode mode) async =>
      Recitation.fromJson(await _api.call(
        '/recitations',
        method: 'POST',
        body: {'versionId': versionId, 'mode': mode.wire, 'body': ''},
      ) as Json);

  Future<List<RecitationSummary>> drafts(String classId) async =>
      _objects(await _api.call('/recitations', query: {'classId': classId}))
          .map(RecitationSummary.fromJson)
          .where((record) => record.isDraft)
          .toList();

  Future<Recitation> recitation(String id) async =>
      Recitation.fromJson(await _api.call('/recitations/$id') as Json);

  Future<Recitation> saveDraft(Recitation draft, String body) async =>
      Recitation.fromJson(await _api.call(
        '/recitations/${draft.id}',
        method: 'PATCH',
        body: {'revision': draft.revision, 'body': body},
      ) as Json);

  Future<Recitation> startAssessment(Recitation draft) async =>
      Recitation.fromJson(await _api.call(
        '/recitations/${draft.id}/evaluate',
        method: 'POST',
        body: {'revision': draft.revision},
      ) as Json);

  Future<Map<String, Assessment>> assessments(String id) async => {
    for (final entry in _objects(await _api.call('/recitations/$id/assessments')))
      entry['knowledgePointId'] as String: Assessment.fromWire(entry['result']),
  };

  Future<void> saveAssessments(String id, Map<String, Assessment> assessments) async {
    await _api.call(
      '/recitations/$id/assessments',
      method: 'PUT',
      body: {
        'items': [
          for (final entry in assessments.entries)
            {'knowledgePointId': entry.key, 'result': entry.value.wire},
        ],
      },
    );
  }

  Future<Recitation> complete(String id) async =>
      Recitation.fromJson(await _api.call('/recitations/$id/complete', method: 'POST') as Json);

  Future<PageData<WeakPoint>> weakPoints(int page, String classId) async =>
      PageData.fromJson(
        await _api.call('/weak-points', query: _pageQuery(page, classId)) as Json,
        WeakPoint.fromJson,
      );

  static Map<String, String> _pageQuery(int page, String classId) => {
    'page': '$page',
    'size': '20',
    'classId': classId,
  };

  Future<List<Json>> studies() async => _objects(await _api.call('/studies'));

  Future<Json> createStudy({required String id, required int goal}) async =>
      await _api.call('/studies', method: 'POST', body: {
        'id': id,
        'mode': 'FOCUS',
        'goal': goal,
        'timerKind': 'COUNTDOWN',
      }) as Json;

  Future<Json> studyEvent(
    String id, {
    required String action,
    required int seq,
    String? reason,
    String? summary,
  }) async =>
      await _api.call('/studies/$id/events', method: 'POST', body: {
        'action': action,
        'seq': seq,
        if (reason != null) 'reason': reason,
        if (summary != null) 'summary': summary,
      }) as Json;
}
