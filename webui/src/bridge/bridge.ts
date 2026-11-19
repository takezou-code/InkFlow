export interface FlowDoc {
  id: string;
  title: string;
  markdown: string;
  version: number;
  updatedAt: number;
}

export interface Bridge {
  list(): Promise<FlowDoc[]>;
  create(title: string): Promise<FlowDoc>;
  load(id: string): Promise<FlowDoc>;
  save(id: string, markdown: string): Promise<FlowDoc>;
  remove(id: string): Promise<void>;
}
