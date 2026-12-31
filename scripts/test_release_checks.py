import unittest
from release_checks import SCREENS, valid_batch, verify_screens


class Gates(unittest.TestCase):
    def test_batch(self):
        for suffix, expected in [('a',False),('ab',True),('a'*48,True),('a'*49,False),
                                 ('aB',False),('a_b',False),('live-01',True)]:
            self.assertEqual(valid_batch('2026-12-31-'+suffix), expected)
        self.assertFalse(valid_batch('2026-02-29-aa'))

    def test_exact_latest(self):
        sha = 'a' * 40
        runs = [dict(name=name, path='.github/workflows/'+file, head_sha=sha, head_branch='main',
                     event='workflow_dispatch', run_number=3, run_attempt=1,
                     status='completed', conclusion='success') for file, name in SCREENS.items()]
        verify_screens(sha, runs)
        for bad in [runs[:-1], runs+[dict(runs[0],run_attempt=2,conclusion='failure')],
                    [dict(run,head_sha='b'*40) for run in runs]]:
            with self.assertRaises(ValueError):
                verify_screens(sha, bad)
