package uk.noammm.kav.data

// What the railway calls a station in English where the ministry's timetable, whose names Kav shows, has other words for it:
// "Savidor Center" is its "Tel Aviv Center". By stop code, for the Stops tab's search alone (Net.hayEn) and shown nowhere.
// From the station list on the railway's own site, on 1 January 2027, held against that week's timetable:
// https://rail-api.rail.co.il/common/api/v1/stations?languageId=English&systemType=2
internal val RAIL_NAMES = mapOf(
    17000 to "Pa'ate Modi'in",
    17010 to "Hutsot HaMifrats",
    17012 to "Akko",
    17016 to "Haifa - Merkaz HaShmona",
    17020 to "Haifa - Hof HaCarmel",
    17026 to "Caesarea - Pardes Hanna",
    17032 to "Bet Yehoshua",
    17038 to "Tel Aviv - Savidor Center",
    17044 to "Petah Tikva - Sgulla",
    17054 to "Bat Yam - HaKomemiyut",
    17070 to "Ashdod - Ad Halom (Metropol)",
    17082 to "Be'er Sheva - North - University",
    17092 to "Kfar Sava - Nordau",
    17098 to "Rishon LeTsiyon - HaRishonim",
    17100 to "Hod HaSharon - Sokolov",
    17104 to "Tel Aviv - HaHagana",
    17110 to "Yokne'am - Kfar Yehoshua",
    17113 to "Migdal Ha'Emek - Kfar Barukh",
    17123 to "HaMifrats Central Station",
)
