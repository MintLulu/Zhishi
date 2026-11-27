import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:zhishi_student/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('shows login form', (tester) async {
    SharedPreferences.setMockInitialValues({});
    await tester.pumpWidget(const ZhishiApp());
    await tester.pump();
    expect(find.text('登录智识有方'), findsOneWidget);
    expect(find.text('没有账号，去注册'), findsOneWidget);
  });
}
