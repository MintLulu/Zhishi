class PasswordRules {
  static const hint = '密码须为 8 至 25 位，只能含数字、大小写字母和 ! ? - + * / . ^';
  static final allowed = RegExp(r'^[0-9A-Za-z!?+\-*/.^]{8,25}$');

  static String? validate(String? value, {required bool registering}) {
    if (value == null || value.isEmpty) return '请输入密码。';
    if (registering && !allowed.hasMatch(value)) return hint;
    return null;
  }
}
