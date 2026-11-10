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
    'stk 1234567890',
    'Xem bảng giá tại https://vendor-site.com/bao-gia nhé',
    'Vào www.agency-event.vn để đặt trực tiếp',
    'Link đăng ký: bit.ly/dat-lich-ngay',
    'Điền form tại forms.gle/xyz123',
    'Giả mạo https://prestigeplanner.vn@evil.com/phish',
    '@https://evil.com',
    '@bit.ly/abc',
    'prestigeplanner.vn.evil.uk',
    'https://prestigeplanner.vn/?redirect=https://evil.com'
  ]) {
    const result = filterContact(input);
    assert.equal(result.masked, true, input);
    assert.ok(result.body.includes(MASK), input);
  }
});

test('leaves ordinary service messages, attachment filenames, and internal platform links intact', () => {
  for (const input of [
    'Chào bạn, tôi cần hỏi về gói dịch vụ âm thanh.',
    '[Tệp đính kèm: bao-gia-am-thanh.pdf]',
    'Vui lòng xem file hop-dong.docx và menu-tiec.xlsx đính kèm nhé.',
    'Xem hồ sơ dịch vụ trên sàn: https://prestigeplanner.vn/marketplace/services/srv-1',
    'Link sự kiện chính thức: https://app.prestige-planner.com/events/evt-99',
    'Local link http://localhost:5173/marketplace/services/srv-1'
  ]) {
    assert.deepEqual(filterContact(input), { body: input, masked: false }, input);
  }
});

test('supports custom platform domains configured via CHAT_ALLOWED_PLATFORM_HOSTS or FRONTEND_URL', () => {
  const prevAllowed = process.env.CHAT_ALLOWED_PLATFORM_HOSTS;
  const prevFrontend = process.env.FRONTEND_URL;
  try {
    process.env.CHAT_ALLOWED_PLATFORM_HOSTS = 'prestige-staging.io, *.my-event-portal.vn';
    process.env.FRONTEND_URL = 'https://portal.custom-prestige.com';

    const allowed1 = 'Xem dịch vụ tại https://app.prestige-staging.io/services/123';
    const allowed2 = 'Xem vé tại https://checkin.my-event-portal.vn/tickets/456';
    const allowed3 = 'Trang chủ https://portal.custom-prestige.com/events';
    const blockedExternal = 'Đặt ngoài sàn tại https://unrelated-competitor.com/deal';

    assert.deepEqual(filterContact(allowed1), { body: allowed1, masked: false });
    assert.deepEqual(filterContact(allowed2), { body: allowed2, masked: false });
    assert.deepEqual(filterContact(allowed3), { body: allowed3, masked: false });
    assert.equal(filterContact(blockedExternal).masked, true);
  } finally {
    if (prevAllowed === undefined) delete process.env.CHAT_ALLOWED_PLATFORM_HOSTS;
    else process.env.CHAT_ALLOWED_PLATFORM_HOSTS = prevAllowed;
    if (prevFrontend === undefined) delete process.env.FRONTEND_URL;
    else process.env.FRONTEND_URL = prevFrontend;
  }
});
