#!/usr/bin/env python3
"""GeoNames TR.txt'ten il/ilçe listesi üretir (CC BY 4.0, https://download.geonames.org/export/dump/TR.zip).

Kullanım: python3 konum_listesi.py TR.txt tr_konum.tsv
"""
import collections
import re
import sys

ALPHABET = "AaBbCcÇçDdEeFfGgĞğHhIıİiJjKkLlMmNnOoÖöPpRrSsŞşTtUuÜüVvYyZz"


def order(name):
    letters = "abcçdefgğhıijklmnoöprsştuüvyz"
    lower = name.replace("İ", "i").replace("I", "ı").lower().replace("â", "a").replace("î", "i")
    return [letters.index(c) if c in letters else -1 for c in lower]


# Kaynaktaki yazım hataları; ilçe olmayan kayıt elenir.
FIXES = {
    "Beypazari": "Beypazarı", "Incesu": "İncesu", "Yahyali": "Yahyalı", "Yesilhisar": "Yeşilhisar",
    "Selcuklu": "Selçuklu", "Ulukisla": "Ulukışla", "Şemdinni": "Şemdinli",
    "Şebin Karahisar": "Şebinkarahisar", "Muradiye / Berkri": "Muradiye",
}
NOT_DISTRICTS = {"Doski Aşireti Bölgesi"}
METROPOLITAN = 30


def plain(name):
    """Türkçe harf farkını siler: kaynak bazı merkez ilçeleri "Corum" diye yazıyor."""
    return name.replace("İ", "i").replace("I", "i").replace("ı", "i").lower().translate(str.maketrans("şğüöçâ", "sguoca"))


def main(source, target):
    rows = [line.rstrip("\n").split("\t") for line in open(source, encoding="utf-8")]
    provinces = {r[10]: r[1] for r in rows if r[7] == "ADM1"}
    seats = {r[10]: (r[4], r[5]) for r in rows if r[7] == "PPLA"}
    districts = collections.defaultdict(dict)
    for r in rows:
        if r[7] != "ADM2":
            continue
        province = provinces[r[10]]
        name = re.sub(r"\s+(İlçesi|Ilcesi|District)$", "", r[1]).strip()
        lat, lon = r[4], r[5]
        if name in NOT_DISTRICTS:
            continue
        name = FIXES.get(name, name)
        if plain(name) in (plain(province), "merkez", plain(province + " Merkez")):
            name = "Merkez"
            lat, lon = seats.get(r[10], (lat, lon))  # ilçe alanının ortası yerine il merkezi
        assert name not in districts[province], (province, name)
        districts[province][name] = (lat, lon)
    total = sum(map(len, districts.values()))
    centers = sum("Merkez" in d for d in districts.values())
    # Büyükşehirlerde merkez ilçe yoktur; diğer 51 ilin her birinde bir tane olmalı.
    assert (len(districts), total, centers) == (81, 973, 81 - METROPOLITAN), (len(districts), total, centers)
    with open(target, "w", encoding="utf-8") as out:
        for province in sorted(districts, key=order):
            for name in sorted(districts[province], key=lambda n: (n != "Merkez", order(n))):
                out.write(f"{province}\t{name}\t{districts[province][name][0]}\t{districts[province][name][1]}\n")
    print(len(districts), "il,", total, "ilçe")


if __name__ == "__main__":
    main(*sys.argv[1:])
