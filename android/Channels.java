package local.q13w.control;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

// russian federal multiplex tv channels from kinopoisk ott v12 api
final class Channels {
    static final class Channel {
        final int number;
        final String name;
        final String contentId;
        final String[] aliases;

        Channel(int number, String name, String contentId, String... aliases) {
            this.number = number;
            this.name = name;
            this.contentId = contentId;
            this.aliases = aliases;
        }
    }

    static final List<Channel> ALL;

    static {
        List<Channel> list = new ArrayList<>();
        // first multiplex
        list.add(new Channel(1, "Первый канал", "4aecd6b37658480180d30b43d03ce502",
            "первый", "первый канал", "1 канал", "1tv", "орт"));
        list.add(new Channel(2, "Россия 1", "49915b0d1520da79aa53f455c2cfa952",
            "россия 1", "россия один", "россия1", "ртр"));
        list.add(new Channel(3, "Матч ТВ", "49d78328c2da6e63b7f3a16c8626862c",
            "матч", "матч тв", "match tv", "match"));
        list.add(new Channel(4, "НТВ", "95887777c6a64be9b5d4400939c79558",
            "нтв", "ntv"));
        list.add(new Channel(5, "Пятый канал", "47b8283f7415edf8b41d91445e77ccbd",
            "пятый", "пятый канал", "5 канал", "петербург 5 канал"));
        list.add(new Channel(6, "Россия К", "4bc29e0e11e8e43d967a080efa7aa1cc",
            "россия к", "россия культура", "культура", "россияк"));
        list.add(new Channel(7, "Россия 24", "405a75b4bf01b6d3a6e0a3aa29a12c70",
            "россия 24", "россия24", "вести 24"));
        list.add(new Channel(8, "Карусель", "44bacd2c139817b0802741d0e7e1f755",
            "карусель", "karusel"));
        list.add(new Channel(9, "ОТР", "485e19b7beaf04a399e1990c9fcaa315",
            "отр", "общественное телевидение россии", "otr"));
        list.add(new Channel(10, "ТВ Центр", "430beb8d7156a3e0b992546ef1dfba4a",
            "твц", "тв центр", "тв центр москва", "tvc"));
        // second multiplex
        list.add(new Channel(11, "РЕН ТВ", "49d798897233a2beacf95f9420c510cc",
            "рен тв", "рен", "рентв", "ren tv"));
        list.add(new Channel(12, "Спас", "41a0f81e79c523d4a8e280aacc8b0e16",
            "спас", "spas"));
        list.add(new Channel(13, "СТС", "4984e085bc8e71ed8693d1071d5f5d3c",
            "стс", "sts"));
        list.add(new Channel(14, "Домашний", "4eb40c4c15b3f1288f4fb53b20557fe0",
            "домашний", "domashny"));
        list.add(new Channel(15, "ТВ-3", "4e4aa9676018adecb1dad8f3f8bda29f",
            "тв 3", "тв3", "tv3", "tv 3"));
        list.add(new Channel(16, "Пятница!", "49b5e09fcc46b6fbbf4ff72811a50239",
            "пятница", "friday"));
        list.add(new Channel(17, "Звезда", "4d1d6979385d28ebab8faae66cd97d72",
            "звезда", "zvezda"));
        list.add(new Channel(18, "Мир", "4c5507619976c5fba5afa33c04583f0b",
            "мир", "мир тв", "mir"));
        list.add(new Channel(19, "ТНТ", "4d95ed1fcbde66eda02d5262102b4c4d",
            "тнт", "tnt"));
        list.add(new Channel(20, "Муз-ТВ", "44a6c897f0765abfa9257926b9dddddd",
            "муз тв", "музтв", "муз", "muz tv"));
        ALL = Collections.unmodifiableList(list);
    }

    static String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT)
            .replace('ё', 'е')
            .replaceAll("[^a-zа-я0-9]+", " ")
            .trim();
    }

    static Channel resolve(String query) {
        String q = normalize(query);
        if (q.isEmpty()) return null;
        // exact channel number or russian ordinal/cardinal word ("19", "канал 19", "второй канал")
        String numStr = q.replaceAll("^телеканал\\s+|^канал\\s+|\\s+телеканал$|\\s+канал$", "").trim();
        int wordNum = parseNumberWord(numStr);
        if (wordNum >= 1 && wordNum <= 20) {
            for (Channel c : ALL) {
                if (c.number == wordNum) return c;
            }
        }
        if (numStr.matches("\\d{1,2}")) {
            int n = Integer.parseInt(numStr);
            for (Channel c : ALL) {
                if (c.number == n) return c;
            }
            return null;
        }
        if ("канал".equals(q) || "телеканал".equals(q)) return null;
        for (Channel c : ALL) {
            if (q.equals(normalize(c.name))) return c;
            for (String a : c.aliases) {
                if (q.equals(normalize(a))) return c;
            }
        }
        // fallback word-boundary match for longer queries
        String pq = " " + q + " ";
        for (Channel c : ALL) {
            String nm = normalize(c.name);
            if (nm.length() >= 3 && (pq.contains(" " + nm + " ") || (" " + nm + " ").contains(pq))) return c;
            for (String a : c.aliases) {
                String na = normalize(a);
                if (na.length() >= 3 && !"канал".equals(na) && pq.contains(" " + na + " ")) return c;
            }
        }
        return null;
    }

    private static int parseNumberWord(String s) {
        switch (s) {
            case "первый": case "один": case "раз": return 1;
            case "второй": case "два": return 2;
            case "третий": case "три": return 3;
            case "четвертый": case "четыре": return 4;
            case "пятый": case "пять": return 5;
            case "шестой": case "шесть": return 6;
            case "седьмой": case "семь": return 7;
            case "восьмой": case "восемь": return 8;
            case "девятый": case "девять": return 9;
            case "десятый": case "десять": return 10;
            case "одиннадцатый": case "одиннадцать": return 11;
            case "двенадцатый": case "двенадцать": return 12;
            case "тринадцатый": case "тринадцать": return 13;
            case "четырнадцатый": case "четырнадцать": return 14;
            case "пятнадцатый": case "пятнадцать": return 15;
            case "шестнадцатый": case "шестнадцать": return 16;
            case "семнадцатый": case "семнадцать": return 17;
            case "восемнадцатый": case "восемнадцать": return 18;
            case "девятнадцатый": case "девятнадцать": return 19;
            case "двадцатый": case "двадцать": return 20;
            default: return -1;
        }
    }

    static String listNames() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ALL.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(ALL.get(i).name);
        }
        return sb.toString();
    }
}
