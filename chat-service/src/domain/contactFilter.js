const MASK = '[Thông tin liên hệ đã được ẩn theo chính sách bảo vệ giao dịch qua sàn]';
const numberWords = new Map(Object.entries({
  khong: '0', mot: '1', hai: '2', ba: '3', bon: '4', tu: '4', nam: '5', lam: '5',
  sau: '6', bay: '7', tam: '8', chin: '9'
}));

function ascii(value) {
  return value.normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/đ/gi, 'd').toLowerCase();
}

// Keep source offsets while normalizing so only detected content is masked.
function normalized(source, convertNumbers = true) {
  const units = [];
  const word = /[\p{L}]+/uy;
  for (let i = 0; i < source.length;) {
    word.lastIndex = i;
    const match = word.exec(source);
    if (match) {
      const key = ascii(match[0]);
      const replacement = (convertNumbers && numberWords.get(key)) || key;
      for (const character of replacement) units.push({ character, start: i, end: i + match[0].length });
      i += match[0].length;
    } else {
      for (const character of ascii(source[i])) units.push({ character, start: i, end: i + 1 });
      i++;
    }
  }
  return units;
}

function filterContact(body) {
  const spans = [];
  const addMatches = (value, pattern, mapper) => {
    for (const match of value.matchAll(pattern)) {
      const span = mapper(match.index, match.index + match[0].length);
      spans.push(span);
    }
  };
  const direct = (start, end) => ({ start, end });
  addMatches(body, /[\p{L}\p{N}._%+-]+\s*(?:@|a\s*còng|a\s*cong)\s*[\p{L}\p{N}.-]+\s*(?:\.|\s+chấm\s+|\s+cham\s+)[\p{L}]{2,}/giu, direct);
  addMatches(body, /(?:https?:\/\/)?(?:zalo\.me|fb\.com|facebook\.com|t\.me|telegram\.me|wa\.me)(?:\/[\w./?=&%-]*)?/gi, direct);
  const units = normalized(body).filter(unit => !/[\s.()\-+]/.test(unit.character));
  const compact = units.map(unit => unit.character).join('');
  const mapped = (start, end) => ({ start: units[start].start, end: units[end - 1].end });
  addMatches(compact, /(?<![\do])(?:\d|o){8,12}(?![\do])/gu, mapped);
  addMatches(compact, /zalo|wechat|whatsapp|telegram|fbcom/gu, mapped);
  addMatches(compact, /stk\d{6,20}/gu, mapped);
  const words = normalized(body, false).filter(unit => !/[\s.()\-+]/.test(unit.character));
  const compactWords = words.map(unit => unit.character).join('');
  addMatches(compactWords, /chuyenkhoanngoai|cktructiep|khongquasan/gu,
    (start, end) => ({ start: words[start].start, end: words[end - 1].end }));
  if (!spans.length) return { body, masked: false };
  spans.sort((a, b) => a.start - b.start || a.end - b.end);
  const merged = [];
  for (const span of spans) {
    const previous = merged[merged.length - 1];
    if (previous && span.start <= previous.end) previous.end = Math.max(previous.end, span.end);
    else merged.push({ ...span });
  }
  let result = '';
  let offset = 0;
  for (const span of merged) {
    result += body.slice(offset, span.start) + MASK;
    offset = span.end;
  }
  return { body: result + body.slice(offset), masked: true };
}

module.exports = { filterContact, MASK };
