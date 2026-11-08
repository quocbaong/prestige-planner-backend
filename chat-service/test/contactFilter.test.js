const assert = require('node:assert/strict');
const test = require('node:test');
const { filterContact, MASK } = require('../src/domain/contactFilter');

test('masks phone numbers, obfuscation, email, external links, and payment bypass phrases', () => {
  for (const input of [
    'Gọi 0901234567 nhé',
    'Gọi không chín không một hai ba bốn năm sáu bảy',
    'Số o9o.123.4567',
    'Email test@example.com',
    'Mail test a còng gmail chấm com',
    'Nhắn zalo.me/abc',
    'Liên lạc t.me',
    'Chuyển khoản ngoài',
    'Không qua sàn',
    'stk 1234567890'
  ]) {
    const result = filterContact(input);
    assert.equal(result.masked, true, input);
    assert.ok(result.body.includes(MASK), input);
  }
});

test('leaves ordinary service messages intact', () => {
  const input = 'Chào bạn, tôi cần hỏi về gói dịch vụ âm thanh.';
  assert.deepEqual(filterContact(input), { body: input, masked: false });
});
