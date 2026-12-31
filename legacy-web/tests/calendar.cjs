const assert = require('assert').strict
const { solar2lunar } = require('../src/utils/calendar')

assert.equal(solar2lunar('2026', '02', '16').lunarFestival, '除夕')
const spring = solar2lunar('2026', '02', '17')
assert.equal(spring.lunarFestival, '春节')
assert.equal(spring.IMonthCn + spring.IDayCn, '正月初一')
assert.equal(solar2lunar(2026, 10, 1).festival, '国庆节')
assert.equal(solar2lunar(2026, 4, 5).Term, '清明')
assert.equal(solar2lunar(2025, 7, 25).IMonthCn, '闰六月')
assert.equal(solar2lunar(2026, 9, 25).lunarFestival, '中秋节')
console.log('Calendar checks passed')
