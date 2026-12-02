"""Output the tools can always print."""
import sys


def utf8_output():
    """Windows Python writes pipes and files in the ANSI code page, which can't encode most text a game or agent
    produces, so printing it would raise. Elsewhere the output is UTF-8 already."""
    if sys.platform == 'win32':
        for stream in (sys.stdout, sys.stderr):
            if stream:
                stream.reconfigure(encoding='utf-8', errors='replace')
