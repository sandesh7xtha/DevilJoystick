import socket
import threading
import unittest

from receiver import PACKET_SIZE, PadState, receive_exact
from test_receiver import ReceiverTests


class LoopbackFramingTest(unittest.TestCase):
    def test_partial_tcp_reads_preserve_packet_framing(self):
        sender, receiver = socket.socketpair()
        state = PadState(23, -10, 20, -30, 40, 50, 60, 0x1234, 0x5678)
        expected = state.pack()

        def send_in_fragments():
            sender.sendall(expected[:3])
            sender.sendall(expected[3:9])
            sender.sendall(expected[9:])
            sender.close()

        thread = threading.Thread(target=send_in_fragments)
        thread.start()
        with receiver:
            packet = receive_exact(receiver, PACKET_SIZE)
        thread.join()
        self.assertEqual(PadState.unpack(packet), state)


if __name__ == "__main__":
    suite = unittest.TestSuite()
    suite.addTests(unittest.defaultTestLoader.loadTestsFromTestCase(ReceiverTests))
    suite.addTests(unittest.defaultTestLoader.loadTestsFromTestCase(LoopbackFramingTest))
    unittest.TextTestRunner(verbosity=2).run(suite)
