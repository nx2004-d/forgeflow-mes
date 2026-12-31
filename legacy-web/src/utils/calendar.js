const { Solar } = require('lunar-javascript')

// 排班页只突出常用节日。休息日仍由工厂日历决定。
const holidays = {
  101: '元旦节', 214: '情人节', 308: '妇女节', 312: '植树节', 401: '愚人节',
  501: '劳动节', 504: '青年节', 512: '护士节', 601: '儿童节', 701: '建党节',
  801: '建军节', 910: '教师节', 1001: '国庆节', 1224: '平安夜', 1225: '圣诞节'
}
const lunarHolidays = {
  101: '春节', 115: '元宵节', 202: '龙抬头', 505: '端午节', 707: '七夕节',
  715: '中元节', 815: '中秋节', 909: '重阳节', 1001: '寒衣节', 1015: '下元节',
  1208: '腊八节', 1223: '北方小年', 1224: '南方小年'
}

function solar2lunar(year, month, day) {
  const solar = Solar.fromYmd(Number(year), Number(month), Number(day))
  const lunar = solar.getLunar()
  const lunarDate = lunar.getMonth() * 100 + lunar.getDay()
  return {
    IMonthCn: lunar.getMonthInChinese() + '月',
    IDayCn: lunar.getDayInChinese(),
    festival: holidays[solar.getMonth() * 100 + solar.getDay()],
    lunarFestival: lunar.getFestivals().includes('除夕') ? '除夕' : lunarHolidays[lunarDate],
    Term: lunar.getJieQi()
  }
}

module.exports = { solar2lunar }
