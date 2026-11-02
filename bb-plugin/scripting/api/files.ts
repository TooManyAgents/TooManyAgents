/** Node's fs/promises, for files in your working folder. */
export interface Files {
  /** raw bytes, e.g. a .schem or .nbt file; up to 2 MB @core */
  readFile(path: string): Promise<Uint8Array>;
  /** text up to 6 MB @core */
  readFile(path: string, encoding: 'utf8'): Promise<string>;
  /** creates missing folders; bytes up to 2 MB @core */
  writeFile(path: string, data: string | Uint8Array): Promise<void>;
}
