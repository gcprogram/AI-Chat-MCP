import unittest

from chat_app.llm_client import ChatClient, LLMError, StreamEvent, is_local_server, warm_up_messages


class LocalServerTest(unittest.TestCase):
    def test_home_network_and_own_computer_count_as_local(self):
        for url in ("http://localhost:1234/v1", "http://127.0.0.1:1234/v1", "http://192.168.0.10:1234/v1", "http://10.0.0.5/v1",
                    "http://172.20.1.2:1234/v1", "http://pc:1234/v1", "http://studio.local:1234/v1", "192.168.0.10:1234",
                    "http://[::1]:1234/v1"):
            self.assertTrue(is_local_server(url), url)

    def test_internet_providers_are_not_warmed(self):
        for url in ("https://api.openai.com/v1", "https://openrouter.ai/api/v1", "http://8.8.8.8/v1", "http://172.32.0.1/v1", ""):
            self.assertFalse(is_local_server(url), url)


class WarmUpTest(unittest.TestCase):
    def test_messages_end_with_a_user_line(self):
        system = {"role": "system", "content": "Du bist Mia."}
        self.assertEqual([system, {"role": "user", "content": "Hallo"}], warm_up_messages([system]))
        history = [system, {"role": "user", "content": "Hi"}]
        self.assertEqual(history, warm_up_messages(history))

    def test_one_token_request_and_errors_are_swallowed(self):
        client = ChatClient("http://localhost:1234/v1")
        calls = []

        def fake_stream(model, messages, **kwargs):
            calls.append((model, messages, kwargs))
            yield StreamEvent("content", "H")

        client.stream_chat = fake_stream
        self.assertTrue(client.warm_up("m", [{"role": "system", "content": "S"}], temperature=0.7, stop=["\nTom:"]))
        model, messages, kwargs = calls[0]
        self.assertEqual(("m", 1, ["\nTom:"]), (model, kwargs["max_tokens"], kwargs["stop"]))
        self.assertEqual("user", messages[-1]["role"])

        def failing(*_args, **_kwargs):
            raise LLMError("Server nicht erreichbar")
            yield  # pragma: no cover

        client.stream_chat = failing
        self.assertFalse(client.warm_up("m", [], temperature=0.7))


if __name__ == "__main__":
    unittest.main()
