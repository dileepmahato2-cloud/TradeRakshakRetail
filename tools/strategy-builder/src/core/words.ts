// Words the platform never shows in text a user writes (rule names, marker labels, notes): it is for
// education, so nothing may read as a trading call. The same pattern as the server's ChartWords.java;
// tests/rules.test.ts checks the two are identical.

export const FORBIDDEN_MESSAGE = 'This word is not allowed. This platform is for education only.';

export const FORBIDDEN_SOURCE =
  '(?<![a-z])(buy|buys|buying|sell|sells|selling|long|short|bull|bulls|bullish|bear|bears|bearish|'
  + 'targets?|stop[\\s_-]*loss(es)?|sl|entry|entries|exit|exits|signals?)(?![a-z])';

const FORBIDDEN = new RegExp(FORBIDDEN_SOURCE, 'i');

export const wordsAllowed = (text: string | null | undefined): boolean => !text || !FORBIDDEN.test(text);
