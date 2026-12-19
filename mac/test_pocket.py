import unittest,tempfile
from pathlib import Path
from unittest.mock import patch
import pocket as p

class Guard(unittest.TestCase):
    def test_one_attempt_per_presence(self):
        for result in ('stored','empty','unconfirmed','retry','busy','absent'):
            with tempfile.TemporaryDirectory() as tmp, patch.object(p,'STATE',Path(tmp)),patch.object(p,'STOP',Path(tmp)/'stop'),patch.object(p,'log'),patch.object(p.time,'sleep'),patch.object(p,'original',return_value='home'),patch.object(p,'cycle',return_value=result) as cycle:
                with patch.object(p,'passive',return_value=True):
                    self.assertEqual(p.armed_cycle(),result)
                def signals():
                    for status in [True,False,True,None,False,True]:
                        yield status
                    p.STOP.touch()
                    yield None
                with patch.object(p,'passive',side_effect=signals()):
                    self.assertEqual(p.armed_cycle(),'stop')
                self.assertEqual(cycle.call_count,1)
                p.STOP.unlink()
                with patch.object(p,'passive',side_effect=[False,False,True]):
                    self.assertEqual(p.armed_cycle(),result)
                self.assertEqual(cycle.call_count,2)

    def test_large_header(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(p,'DEST',Path(tmp)),patch.object(p.time,'sleep'),patch.object(p.shutil,'disk_usage') as disk,patch.object(p.subprocess,'run') as get:
            disk.return_value.free=150000000000
            huge=(1<<32)+10
            with patch.object(p,'size',side_effect=[huge,huge+1]),self.assertRaises(RuntimeError):
                p.save(self.name,'url',10,p.now()+30)
            get.assert_not_called()
            with patch.object(p,'size',return_value=huge),self.assertRaises(FileNotFoundError):
                p.save(self.name,'url',10,p.now()+30)
            self.assertIn(str(huge),get.call_args[0][0])

    def test_join(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(p,'STATE',Path(tmp)),patch.object(p,'STOP',Path(tmp)/'stop'),patch.object(p,'log'),patch.object(p.time,'sleep'),patch.object(p,'network_id',return_value='known'),patch.object(p,'address',return_value='home'),patch.object(p,'internet',return_value=True),patch.object(p,'restore') as restore,patch.object(p,'collect',return_value='empty') as collect:
            for event in ['REDACTED','NO_TARGET','ASSOC_ERROR -3900','ASSOCIATED']:
                def start(args,**kwargs):
                    Path(args[args.index('--stdout')+1]).write_text('TARGET\nPAIRED\nAP_READY\n'+event+'\n')
                with patch.object(p.subprocess,'run',side_effect=start),patch.object(p,'camera',side_effect=[False,event=='ASSOCIATED']):
                    if event=='REDACTED':
                        with self.assertRaises(RuntimeError):p.cycle('home',1)
                    else:self.assertEqual(p.cycle('home',1),'empty' if event=='ASSOCIATED' else 'retry')
                restore.assert_called_once_with('home','home',True,'known')
                restore.reset_mock()
                self.assertEqual(collect.call_count,int(event=='ASSOCIATED'))

    name='DJI_20270101000000_0057_D.MP4'
    @patch.object(p,'BASE','DJI_20270101000000_0056_D.MP4')
    def test_names(self):
        row='1\tDCIM/DJI_001/'+self.name+'\t10\n'
        self.assertEqual(len(p.candidates(row+row+row.replace(self.name,p.BASE))),1)
        for bad in (row.replace('DJI_001','..'),row.replace('1\t','9\t',1),row+row.replace('\t10','\t11')):
            with self.assertRaises(ValueError):p.candidates(bad)

    def test_file(self):
        def write(args,**kwargs):
            args[args.index('-o')+1].write_bytes(b'0123456789')
        with tempfile.TemporaryDirectory() as tmp, patch.object(p,'DEST',Path(tmp)),patch.object(p,'log'),patch.object(p.time,'sleep'),patch.object(p.subprocess,'run',side_effect=write) as run,patch.object(p.shutil,'disk_usage') as space:
            space.return_value.free=150000000000
            for sizes in ([10,11],[10,10,11],[9]):
                with patch.object(p,'size',side_effect=sizes), self.assertRaises(RuntimeError):
                    p.save(self.name,'url',10,p.now()+30)
                self.assertEqual(list(Path(tmp).iterdir()),[])
            with patch.object(p,'size',return_value=10):
                self.assertTrue(p.save(self.name,'url',10,p.now()+30))
                self.assertFalse(p.save(self.name,'url',10,p.now()+30))
                self.assertEqual(run.call_count,2)
                self.assertEqual((Path(tmp)/self.name).read_bytes(),b'0123456789')
