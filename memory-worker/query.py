"""Hermes client: local socket only, no archive keys or database access."""
import argparse
import json
import socket

parser = argparse.ArgumentParser()
parser.add_argument("op",choices=["search","report","status"])
parser.add_argument("query",nargs="?",default="")
parser.add_argument("--day")
parser.add_argument("--limit",type=int,default=5)
parser.add_argument("--place",action="store_true")
with socket.socket(socket.AF_UNIX) as s:
    s.settimeout(20)
    s.connect("/opt/data/clawhark/memory.sock")
    s.sendall(json.dumps(vars(parser.parse_args())).encode()+b"\n")
    print(s.makefile("r").readline(),end="")
