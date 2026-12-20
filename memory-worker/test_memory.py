import sqlite3
import unittest

from archive import Archive, speaker, safe_place, windows

class Tests(unittest.TestCase):
    def setUp(self):
        self.db = Archive(sqlite3.connect(":memory:"))

    def test_silence_complete_without_memory(self):
        self.db.store("a", "2026-12-20 11:00:00", 30, [], [], None)
        self.assertTrue(self.db.done("a"))
        self.assertEqual(self.db.counts()["segments"], 0)

    def test_duplicate_and_rollback(self):
        row = (1, 5, "S1", "встреча", [0.1, 0.2])
        for _ in range(2):
            self.db.store("a","2026-12-20 11:00:00",9,[row],[],None)
        self.assertEqual(self.db.counts()["segments"],1)
        with self.assertRaises(Exception):
            self.db.store("b","2026-12-20 11:00:00",9,[row,(0,1)],[],None)
        self.assertFalse(self.db.done("b"))

    def test_speaker(self):
        self.assertEqual(speaker(2, 4, [(1, 2.1, 0),(2.2, 4.1, 2)]),"S3")
        self.assertEqual(speaker(0, 1, []),"?")

    def test_location(self):
        self.assertIsNone(safe_place("1,2,900000,55"))
        self.assertIsNone(safe_place("nan,2,0,20"))
        self.assertIsNone(safe_place(None))
        self.assertIsNotNone(safe_place("55.123,37.555,30000,200"))

    def test_window(self):
        rows=[(0,2,"S1","раз"),(4,8,"S1","два"),(10,14,"S2","три"),(72,81,"S2","потом")]
        self.assertEqual(len(windows(rows)),3)
        self.assertEqual(windows(rows)[0][-1],"раз два")

    def test_date_range(self):
        row = (0, 5, "S1", "планы на год", [0.0,1.0])
        self.db.store("a","2026-12-20 11:00:00",9,[row],[],None)
        self.assertEqual(len(self.db.search("планы",[0.,1.],"2026-12-20",5)),1)
        self.assertEqual(self.db.search("планы",[0.,1.],"2026-12-21",5),[])

    def test_only_nearby_past_samples(self):
        from archive import place_at
        path = safe_place("0,55.123,37.123,10000,110;307,55.122,37.124,5000,135")
        self.assertIsNone(place_at(path, 305))
        self.assertEqual(place_at(path, 310)["age_s"],8)
        self.assertIsNone(place_at(path, 670))
        self.assertIsNone(place_at(safe_place("0,55,37,599000,30"),30))

    def test_idle_audio_is_not_diarized_for_half_an_hour(self):
        from archive import voiced_ranges
        bounds = voiced_ranges([(50.,51.,"test"),(51.,52.,"test"),(1500.,1501.,"test")],1800)
        self.assertEqual(len(bounds),2)
        self.assertLess(sum(b-a for a,b in bounds),15)
        self.assertTrue(bounds[0][0] < 50 and bounds[-1][1] > 1501)
