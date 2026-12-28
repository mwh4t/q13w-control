package main

import (
	"sort"
	"strings"
)

type keySpec struct {
	Name   string
	Report uint8  // 1 keyboard, 2 consumer
	Usage  uint16 // hid usage id
}

var canonicalKeys = map[string]keySpec{
	// navigation
	"up":    {Name: "up", Report: 1, Usage: 0x0052},
	"down":  {Name: "down", Report: 1, Usage: 0x0051},
	"left":  {Name: "left", Report: 1, Usage: 0x0050},
	"right": {Name: "right", Report: 1, Usage: 0x004F},
	"ok":    {Name: "ok", Report: 2, Usage: 0x0041},
	"enter": {Name: "enter", Report: 1, Usage: 0x0028},
	"back":  {Name: "back", Report: 2, Usage: 0x0224},
	"home":  {Name: "home", Report: 2, Usage: 0x0223},
	"menu":  {Name: "menu", Report: 2, Usage: 0x0040},

	// projector buttons
	"settings":    {Name: "settings", Report: 2, Usage: 0x00CD},    // generic.kl key 164 TV_SETTING
	"source":      {Name: "source", Report: 1, Usage: 0x0055},      // generic.kl key 55 KEY_SOURCE
	"bluetooth":   {Name: "bluetooth", Report: 1, Usage: 0x006E},   // generic.kl key 189 BLUETOOTH
	"focus_minus": {Name: "focus_minus", Report: 1, Usage: 0x006F}, // generic.kl key 190 ELECTRIC_FOCUS_L
	"focus_plus":  {Name: "focus_plus", Report: 1, Usage: 0x006B},  // generic.kl key 186 ELECTRIC_FOCUS_R

	// volume and power
	"vol_up":   {Name: "vol_up", Report: 2, Usage: 0x00E9},
	"vol_down": {Name: "vol_down", Report: 2, Usage: 0x00EA},
	"mute":     {Name: "mute", Report: 2, Usage: 0x00E2},
	"power":    {Name: "power", Report: 2, Usage: 0x0030},

	// media
	"play":         {Name: "play", Report: 2, Usage: 0x00B0},
	"pause":        {Name: "pause", Report: 2, Usage: 0x00B1},
	"stop":         {Name: "stop", Report: 2, Usage: 0x00B7},
	"next":         {Name: "next", Report: 2, Usage: 0x00B5},
	"prev":         {Name: "prev", Report: 2, Usage: 0x00B6},
	"rewind":       {Name: "rewind", Report: 2, Usage: 0x00B4},
	"fast_forward": {Name: "fast_forward", Report: 2, Usage: 0x00B3},

	// extra text keys
	"space":     {Name: "space", Report: 1, Usage: 0x002C},
	"backspace": {Name: "backspace", Report: 1, Usage: 0x002A},
	"tab":       {Name: "tab", Report: 1, Usage: 0x002B},
	"escape":    {Name: "escape", Report: 1, Usage: 0x0029},

	// digits
	"1": {Name: "1", Report: 1, Usage: 0x001E},
	"2": {Name: "2", Report: 1, Usage: 0x001F},
	"3": {Name: "3", Report: 1, Usage: 0x0020},
	"4": {Name: "4", Report: 1, Usage: 0x0021},
	"5": {Name: "5", Report: 1, Usage: 0x0022},
	"6": {Name: "6", Report: 1, Usage: 0x0023},
	"7": {Name: "7", Report: 1, Usage: 0x0024},
	"8": {Name: "8", Report: 1, Usage: 0x0025},
	"9": {Name: "9", Report: 1, Usage: 0x0026},
	"0": {Name: "0", Report: 1, Usage: 0x0027},
}

var keyAliases = map[string]string{
	"вверх":            "up",
	"стрелка вверх":    "up",
	"вниз":             "down",
	"стрелка вниз":     "down",
	"влево":            "left",
	"стрелка влево":    "left",
	"налево":           "left",
	"вправо":           "right",
	"стрелка вправо":   "right",
	"направо":          "right",
	"ок":               "ok",
	"окей":             "ok",
	"центр":            "ok",
	"выбор":            "ok",
	"выбрать":          "ok",
	"подтвердить":      "ok",
	"select":           "ok",
	"dpad_center":      "ok",
	"ввод":             "enter",
	"назад":            "back",
	"вернуться":        "back",
	"домой":            "home",
	"главная":          "home",
	"главный экран":    "home",
	"меню":             "menu",
	"опции":            "menu",
	"настройка":        "settings",
	"настройки":        "settings",
	"шестеренка":       "settings",
	"шестеренку":       "settings",
	"шестерёнка":       "settings",
	"шестерёнку":       "settings",
	"tv_setting":       "settings",
	"источник":         "source",
	"вход":             "source",
	"hdmi":             "source",
	"key_source":       "source",
	"блютуз":           "bluetooth",
	"блютус":           "bluetooth",
	"bt":               "bluetooth",
	"фокус минус":      "focus_minus",
	"фокус-":           "focus_minus",
	"focus-":           "focus_minus",
	"f-":               "focus_minus",
	"f_minus":          "focus_minus",
	"фокус плюс":       "focus_plus",
	"фокус+":           "focus_plus",
	"focus+":           "focus_plus",
	"f+":               "focus_plus",
	"f_plus":           "focus_plus",
	"громче":           "vol_up",
	"громкость плюс":   "vol_up",
	"volume_up":        "vol_up",
	"vol+":             "vol_up",
	"тише":             "vol_down",
	"громкость минус":  "vol_down",
	"volume_down":      "vol_down",
	"vol-":             "vol_down",
	"без звука":        "mute",
	"выключи звук":     "mute",
	"выключить звук":   "mute",
	"заглуши":          "mute",
	"мут":              "mute",
	"мьют":             "mute",
	"питание":          "power",
	"кнопка питания":   "power",
	"пуск":             "power",
	"плей":             "play",
	"играй":            "play",
	"воспроизведение":  "play",
	"пауза":            "pause",
	"стоп":             "stop",
	"дальше":           "next",
	"следующий":        "next",
	"предыдущий":       "prev",
	"перемотка назад":  "rewind",
	"перемотка вперед": "fast_forward",
	"перемотка вперёд": "fast_forward",
	"пробел":           "space",
	"удалить":          "backspace",
	"стереть":          "backspace",
	"таб":              "tab",
	"esc":              "escape",
}

func resolveKey(raw string) (keySpec, bool) {
	norm := strings.ToLower(strings.TrimSpace(raw))
	if norm == "" {
		return keySpec{}, false
	}
	if spec, ok := canonicalKeys[norm]; ok {
		return spec, true
	}
	if canon, ok := keyAliases[norm]; ok {
		return canonicalKeys[canon], true
	}
	norm = strings.ReplaceAll(norm, "-", "_")
	norm = strings.ReplaceAll(norm, " ", "_")
	if spec, ok := canonicalKeys[norm]; ok {
		return spec, true
	}
	return keySpec{}, false
}

func supportedKeyNames() []string {
	out := make([]string, 0, len(canonicalKeys))
	for k := range canonicalKeys {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
