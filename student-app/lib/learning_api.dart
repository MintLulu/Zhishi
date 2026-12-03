import 'package:flutter/foundation.dart' show kIsWeb;

import 'api.dart';

const _f3Flow = 'F3_V02';
const _assessmentTimeout = Duration(seconds: 55);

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

  static Assessment? tryFromWire(Object? value) {
    for (final result in values) {
      if (result.wire == value) return result;
    }
    return null;
  }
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
      body = json['body'] as String,
      supplementBody = json['supplementBody'] as String? ?? '',
      enhanced = json['flow'] == _f3Flow;

  final String id;
  final String versionId;
  final RecitationMode mode;
  final String state;
  final String stage;
  final int revision;
  final String body;
  final String supplementBody;
  final bool enhanced;

  bool get isDraft => state == 'DRAFT' || state == 'ASSESS';
  bool get isTwoStageChallenge => enhanced && mode == RecitationMode.challenge;
  bool get isIndependent => isTwoStageChallenge && stage == 'DRAFT';
  bool get isSupplement => isTwoStageChallenge && stage == 'SUPPLEMENT';
  bool get canEditBody => isDraft && (stage == 'DRAFT' || isSupplement);
  String get editableBody => isSupplement ? supplementBody : body;
  String get title => _recitationTitle(mode, enhanced);
}

class AssessmentSnapshot {
  AssessmentSnapshot.fromJson(Json json)
    : items = _assessmentItems(json), revision = json['revision'] as int;

  final Map<String, Assessment> items;
  final int revision;
}

class AssessmentSuggestion {
  const AssessmentSuggestion(this.pointId, this.result, this.reason, this.source, this.quote);

  final String pointId;
  final Assessment result;
  final String reason;
  final String source;
  final String quote;

  String get sourceLabel => switch (source) {
    'INDEPENDENT' => '独立复述',
    'SUPPLEMENT' => '后续补充',
    'HINT' => '提示复述',
    _ => '未找到对应内容',
  };

  static AssessmentSuggestion? tryFromJson(Object? item, Recitation record) {
    if (item is! Json) return null;
    final id = item['knowledgePointId'];
    final result = Assessment.tryFromWire(item['result']);
    final reason = item['reason'];
    final source = item['source'];
    final quote = item['quote'];
    if (id is! String ||
        result == null ||
        reason is! String ||
        reason.trim().isEmpty ||
        source is! String ||
        quote is! String) {
      return null;
    }
    if (source == 'NOT_FOUND') {
      if (quote.isNotEmpty || result != Assessment.missed) return null;
    } else {
      final text = switch (source) {
        'INDEPENDENT' when record.isTwoStageChallenge => record.body,
        'SUPPLEMENT' when record.isTwoStageChallenge => record.supplementBody,
        'HINT' when record.mode == RecitationMode.hint => record.body,
        _ => '',
      };
      if (quote.trim().isEmpty || !text.contains(quote)) return null;
    }
    return AssessmentSuggestion(id, result, reason, source, quote);
  }
}

class Preassessment {
  Preassessment.fromJson(Json json, Recitation record)
    : available = json['available'] == true,
      revision = json['revision'] as int,
      message = json['message'] as String?,
      suggestions = [
        for (final item in json['items'] as List? ?? const [])
          if (AssessmentSuggestion.tryFromJson(item, record) case final suggestion?)
            suggestion,
      ];

  final bool available;
  final int revision;
  final String? message;
  final List<AssessmentSuggestion> suggestions;
}

class AssessmentReply {
  AssessmentReply.fromJson(Json json)
    : available = json['available'] == true,
      revision = json['revision'] as int,
      kind = json['kind'] as String?,
      message = json['message'] as String? ?? '',
      pointId = json['knowledgePointId'] as String?,
      result = Assessment.tryFromWire(json['result']);

  final bool available;
  final int revision;
  final String? kind;
  final String message;
  final String? pointId;
  final Assessment? result;
}

Map<String, Assessment> _assessmentItems(Object? data) => {
  for (final item in _objects(data))
    item['knowledgePointId'] as String: Assessment.fromWire(item['result']),
};

List<Json> _wireSelections(Map<String, Assessment> selections) => [
  for (final entry in selections.entries)
    {'knowledgePointId': entry.key, 'result': entry.value.wire},
];

class RecitationSummary {
  RecitationSummary.fromJson(Json json)
    : id = json['id'] as String,
      title = json['title'] as String,
      version = json['version'] as int,
      mode = RecitationMode.fromWire(json['mode']),
      state = json['state'] as String,
      updatedAt = _serverTime(json['updated']),
      enhanced = json['flow'] == _f3Flow;

  final String id;
  final String title;
  final int version;
  final RecitationMode mode;
  final String state;
  final DateTime? updatedAt;
  final bool enhanced;

  bool get isDraft => state == 'DRAFT' || state == 'ASSESS';
  String get displayMode => _recitationTitle(mode, enhanced);
}

String _recitationTitle(RecitationMode mode, bool enhanced) =>
    !enhanced && mode == RecitationMode.challenge ? '历史复述' : mode.label;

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

class AiConnectionPreset {
  AiConnectionPreset.fromJson(Json json)
      : id = json['id'] as String,
        label = json['label'] as String,
        protocol = json['protocol'] as String,
        endpoint = json['endpoint'] as String,
        model = json['model'] as String?;

  final String id;
  final String label;
  final String protocol;
  final String endpoint;
  final String? model;
}

class AiConnectionSettings {
  AiConnectionSettings.fromJson(Json json)
      : configured = json['configured'] == true,
        storageReady = json['storageReady'] == true,
        protocol = json['protocol'] as String?,
        endpoint = json['endpoint'] as String?,
        model = json['model'] as String?,
        presets = (json['presets'] as List).cast<Json>()
            .map(AiConnectionPreset.fromJson).toList();

  final bool configured;
  final bool storageReady;
  final String? protocol;
  final String? endpoint;
  final String? model;
  final List<AiConnectionPreset> presets;
}

class LearningApi {
  const LearningApi(this._api);
  final Api _api;

  bool get canWriteAiSettings {
    final base = _api.baseUrl;
    return base != null && _secureAiUri(base) &&
        (!kIsWeb || _secureAiUri(Uri.base));
  }

  static bool _secureAiUri(Uri uri) =>
      uri.host.isNotEmpty && uri.userInfo.isEmpty && (
        uri.scheme == 'https' ||
        (uri.scheme == 'http' &&
          const {'localhost', '127.0.0.1', '::1'}.contains(uri.host))
      );

  Future<AiConnectionSettings> aiSettings() async =>
      AiConnectionSettings.fromJson(await _api.call('/ai/settings') as Json);

  Future<AiConnectionSettings> saveAiSettings({
    required String protocol,
    required String endpoint,
    required String model,
    required String apiKey,
  }) async {
    if (!canWriteAiSettings) {
      throw ApiException(0, 'AI_SETTINGS_INSECURE_TRANSPORT',
          '请通过 HTTPS 或本机回环地址连接智识有方后保存密钥。');
    }
    return AiConnectionSettings.fromJson(await _api.call(
      '/ai/settings',
      method: 'PUT',
      body: {
        'protocol': protocol,
        'endpoint': endpoint,
        'model': model,
        if (apiKey.isNotEmpty) 'apiKey': apiKey,
      },
    ) as Json);
  }

  Future<bool> testAiConnection() async {
    final reply = await _api.call('/ai/settings/test', method: 'POST',
        timeout: const Duration(seconds: 45)) as Json;
    return reply['available'] == true;
  }

  Future<AiConnectionSettings> deleteAiSettings() async =>
      AiConnectionSettings.fromJson(
        await _api.call('/ai/settings', method: 'DELETE') as Json,
      );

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

  Future<Recitation> createDraft(
    String versionId,
    RecitationMode mode, {
    bool enhanced = false,
    String? id,
  }) async => Recitation.fromJson(await _api.call(
    '/recitations',
    method: 'POST',
    body: {
      if (id != null) 'id': id,
      if (enhanced) 'flow': _f3Flow,
      'versionId': versionId,
      'mode': mode.wire,
      'body': '',
    },
  ) as Json);

  Future<List<RecitationSummary>> drafts(String classId) async {
    final records = <RecitationSummary>[];
    final seenCursors = <String>{};
    String? cursor;
    do {
      final page = await _api.call(
        '/recitations/drafts',
        query: {'classId': classId, if (cursor != null) 'cursor': cursor},
      ) as Json;
      records.addAll(_objects(page).map(RecitationSummary.fromJson));
      cursor = page['nextCursor'] as String?;
      if (cursor != null && !seenCursors.add(cursor)) {
        throw ApiException(0, 'INVALID_RESPONSE', '复述草稿列表响应异常，请重试。');
      }
    } while (cursor != null);
    return records;
  }

  Future<Recitation> recitation(String id) async =>
      Recitation.fromJson(await _api.call('/recitations/$id') as Json);

  Future<Recitation> saveDraft(Recitation draft, String body) async =>
      Recitation.fromJson(await _api.call(
        '/recitations/${draft.id}',
        method: 'PATCH',
        body: {
          if (draft.enhanced) 'flow': _f3Flow,
          'revision': draft.revision,
          draft.isSupplement ? 'supplementBody' : 'body': body,
        },
      ) as Json);

  Future<Recitation> sealFirst(Recitation draft, String body, {required bool skipFirst}) async =>
      Recitation.fromJson(await _api.call(
        '/recitations/${draft.id}/seal-first',
        method: 'POST',
        body: {'revision': draft.revision, 'body': body, 'skipFirst': skipFirst},
      ) as Json);

  Future<List<String>> challengeKeywords(String id) async {
    final data = await _api.call('/recitations/$id/challenge-keywords') as Json;
    return (data['terms'] as List).cast<String>();
  }

  Future<Recitation> startAssessment(Recitation draft) async =>
      Recitation.fromJson(await _api.call(
        '/recitations/${draft.id}/evaluate',
        method: 'POST',
        body: {
          if (draft.enhanced) 'flow': _f3Flow,
          'revision': draft.revision,
        },
      ) as Json);

  Future<Map<String, Assessment>> assessments(String id) async =>
      _assessmentItems(await _api.call('/recitations/$id/assessments'));

  Future<AssessmentSnapshot> assessmentSnapshot(String id) async =>
      AssessmentSnapshot.fromJson(await _api.call('/recitations/$id/assessments') as Json);

  Future<AssessmentSnapshot?> saveAssessments(
    String id,
    Map<String, Assessment> assessments, {
    int? revision,
  }) async {
    final response = await _api.call(
      '/recitations/$id/assessments',
      method: 'PUT',
      body: {
        'items': _wireSelections(assessments),
        if (revision != null) 'revision': revision,
      },
    );
    return revision == null ? null : AssessmentSnapshot.fromJson(response as Json);
  }

  Future<Recitation> complete(String id, {int? revision}) async =>
      Recitation.fromJson(await _api.call(
        '/recitations/$id/complete',
        method: 'POST',
        body: revision == null ? null : {'revision': revision},
      ) as Json);

  Future<Preassessment> preassessment(Recitation record, int revision) async =>
      Preassessment.fromJson(await _api.call(
        '/recitations/${record.id}/preassessment',
        method: 'POST',
        body: {'revision': revision},
        timeout: _assessmentTimeout,
      ) as Json, record);

  Future<AssessmentReply> assessmentChat(
    String id, {
    required int revision,
    required String message,
    required Map<String, Assessment> selections,
    String? targetPointId,
  }) async => AssessmentReply.fromJson(await _api.call(
    '/recitations/$id/assessment-chat',
    method: 'POST',
    body: {
      'revision': revision,
      'message': message,
      'selections': _wireSelections(selections),
      if (targetPointId != null) 'targetKnowledgePointId': targetPointId,
    },
    timeout: _assessmentTimeout,
  ) as Json);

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
