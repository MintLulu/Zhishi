import 'package:flutter_test/flutter_test.dart';
import 'package:zhishi_student/password_rules.dart';

void main() {
  test('accepts 8–25 allowed characters on register', () {
    expect(PasswordRules.validate('Ab1!xxxx', registering: true), isNull);
    expect(PasswordRules.validate('Pass12.^', registering: true), isNull);
    expect(PasswordRules.validate('a' * 25, registering: true), isNull);
  });

  test('rejects empty, short, long, or illegal register passwords', () {
    expect(PasswordRules.validate('', registering: true), '请输入密码。');
    expect(PasswordRules.validate('Abc1!', registering: true), PasswordRules.hint);
    expect(PasswordRules.validate('a' * 26, registering: true), PasswordRules.hint);
    expect(PasswordRules.validate('Abcdefg1#', registering: true), PasswordRules.hint);
  });

  test('login only requires a non-empty password', () {
    expect(PasswordRules.validate('legacy#pass', registering: false), isNull);
    expect(PasswordRules.validate('', registering: false), '请输入密码。');
  });
}
